package com.shvya.callintelligence.workers

import android.content.Context
import android.util.Base64
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.shvya.callintelligence.calls.RecorderController
import com.shvya.callintelligence.calls.CapturedRecordingMatch
import com.shvya.callintelligence.data.AppDatabase
import com.shvya.callintelligence.net.ApiClient
import com.shvya.callintelligence.net.AuthStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class RecorderCollectionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = mutex.withLock {
        val auth = AuthStore(applicationContext)
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return@withLock Result.success()
        if (!auth.canTrack()) return@withLock Result.success()
        val prefs = RecorderController.preferences(applicationContext, account)
        if (!prefs.getBoolean("enabled", false)) return@withLock Result.success()
        try {
            if (!RecorderController.recover(applicationContext, account)) return@withLock Result.retry()
            val recordings = RecorderController.exchange(applicationContext, account, "list") { JSONArray(it.readUTF()) }
            val dao = AppDatabase.get(applicationContext, account).callDao()
            val api = ApiClient(applicationContext, session)
            var retry = false
            for (index in 0 until recordings.length()) {
                if (auth.readSession().generation != session.generation || !auth.canTrack() ||
                    !prefs.getBoolean("enabled", false)) return@withLock Result.success()
                val metadata = recordings.getJSONObject(index)
                val id = UUID.fromString(metadata.getString("id")).toString()
                val ownership = prefs.getString("owner_$id", "")
                if (ownership.isNullOrBlank()) {
                    // Account-specific credentials scope retained audio to this workspace login.
                    prefs.edit().putString("status", "recording_needs_review").apply()
                    continue
                }
                val source = prefs.getString("source_$id", "android_sim")
                val started = metadata.getLong("started_at")
                val ended = metadata.getLong("ended_at")
                val matches = dao.allRecordingCandidates(ended - 10_000, ended + 10_000)
                val exactId = prefs.getString("call_$id", "").orEmpty()
                val manual = prefs.getString("manual_$id", "").orEmpty()
                val call = if (manual.isNotBlank()) dao.answeredCallByRemoteId(manual)
                    else CapturedRecordingMatch.choose(started, ended, source.orEmpty(), exactId, matches)
                val rejected = matches.filter { candidate ->
                    val sameSource = if (source == "android_sim")
                        !candidate.sourceCallId.startsWith("whatsapp") else candidate.sourceCallId.startsWith("$source:")
                    sameSource && (exactId.isBlank() || candidate.sourceCallId == exactId) &&
                        candidate.startedAt <= started + 3000 && candidate.endedAt > started
                }.singleOrNull()
                if (manual.isBlank() && call == null && rejected != null && rejected.status != "answered" &&
                    System.currentTimeMillis() - ended > 120_000) {
                    RecorderController.exchange(applicationContext, account, "ack", id) { it.readUTF() }
                    prefs.edit().remove("owner_$id").remove("source_$id").remove("call_$id").remove("manual_$id").apply()
                    continue
                }
                if (call == null || call.remoteCallId.isBlank()) {
                    if (System.currentTimeMillis() - ended > 86_400_000) {
                        prefs.edit().putString("status", "recording_needs_review").apply()
                    } else retry = true
                    continue
                }
                val bytes = RecorderController.exchange(applicationContext, account, "fetch", id) { input ->
                    val size = input.readInt()
                    require(size in 1..16 * 1024 * 1024)
                    ByteArray(size).also { input.readFully(it) }
                }
                if (auth.readSession().generation != session.generation || !prefs.getBoolean("enabled", false)) {
                    return@withLock Result.success()
                }
                val response = api.authorizedPost(
                    "api/v1/call-intelligence/calls/" + call.remoteCallId + "/media/",
                    JSONObject().put("audio_base64", Base64.encodeToString(bytes, Base64.NO_WRAP)),
                )
                if (response.successful) {
                    RecorderController.exchange(applicationContext, account, "ack", id) { it.readUTF() }
                    prefs.edit().remove("owner_$id").remove("source_$id").remove("call_$id").remove("manual_$id").apply()
                } else if (response.code in setOf(400, 409)) {
                    prefs.edit().putString("status", "recording_needs_review").apply()
                } else {
                    retry = true
                }
            }
            if (retry) Result.retry() else Result.success()
        } catch (exc: CancellationException) {
            throw exc
        } catch (_: Exception) {
            prefs.edit().putString("status", "collection_retry").apply()
            Result.retry()
        }
    }
    companion object { private val mutex = Mutex() }
}
