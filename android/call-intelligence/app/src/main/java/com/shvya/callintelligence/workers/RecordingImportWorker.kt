package com.shvya.callintelligence.workers

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.shvya.callintelligence.calls.RecordingFolder
import com.shvya.callintelligence.calls.RecordingMatch
import com.shvya.callintelligence.data.AppDatabase
import com.shvya.callintelligence.net.ApiClient
import com.shvya.callintelligence.net.AuthStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class RecordingImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = mutex.withLock {
        val auth = AuthStore(applicationContext)
        val session = auth.readSession()
        val account = inputData.getString("account_id") ?: return@withLock Result.success()
        if (auth.accountId(session) != account || !auth.canTrack()) return@withLock Result.success()
        val prefs = RecordingFolder.preferences(applicationContext, account)
        val folder = prefs.getString("folder", "").orEmpty()
        if (folder.isBlank()) return@withLock Result.success()
        val tree = Uri.parse(folder)
        val resolver = applicationContext.contentResolver
        val dao = AppDatabase.get(applicationContext, account).callDao()
        val api = ApiClient(applicationContext, session)
        var retry = false
        var review = 0
        try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree),
            )
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            resolver.query(children, columns, null, null, null)?.use { rows ->
                var uploaded = 0
                while (rows.moveToNext() && uploaded < 10) {
                    if (auth.readSession().generation != session.generation || !auth.canTrack() ||
                        prefs.getString("folder", "") != folder) return@withLock Result.success()
                    val id = rows.getString(0)
                    val name = rows.getString(1).orEmpty()
                    val mime = rows.getString(2).orEmpty()
                    val modified = rows.getLong(3)
                    val size = rows.getLong(4)
                    if (!mime.startsWith("audio/") || modified <= 0 || size <= 0) continue
                    val key = MessageDigest.getInstance("SHA-256")
                        .digest(("$folder:$id:$modified:$size").toByteArray())
                        .joinToString("") { "%02x".format(it) }
                    if (prefs.contains("done_$key") || prefs.contains("review_$key")) continue
                    if (size > 16 * 1024 * 1024) {
                        prefs.edit().putString("review_$key", "Audio exceeds 16 MB").apply()
                        review++
                        continue
                    }
                    if (System.currentTimeMillis() - modified < 120_000) { retry = true; continue }
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    val metadata = MediaMetadataRetriever()
                    val duration = try {
                        metadata.setDataSource(applicationContext, uri)
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    } catch (_: RuntimeException) {
                        null
                    } finally { metadata.release() }
                    val candidates = dao.recordingCandidates(modified - 120_000, modified + 120_000)
                    val call = duration?.let { RecordingMatch.choose(name, modified, it, candidates) }
                    if (call == null) { review++; continue }
                    prefs.edit().putString("call_" + call.id, "Recording found · Waiting for upload").apply()
                    if (call.remoteCallId.isBlank()) { retry = true; continue }
                    val audio = resolver.openInputStream(uri)?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > 16 * 1024 * 1024) throw java.io.IOException("File grew")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } ?: throw java.io.IOException("Recording unavailable")
                    if (audio.size.toLong() != size) { retry = true; continue }
                    if (auth.readSession().generation != session.generation ||
                        prefs.getString("folder", "") != folder) return@withLock Result.success()
                    val response = api.authorizedPost(
                        "api/v1/call-intelligence/calls/" + call.remoteCallId + "/media/",
                        JSONObject().put("audio_base64", Base64.encodeToString(audio, Base64.NO_WRAP)),
                    )
                    when {
                        response.successful -> {
                            prefs.edit().putString("done_$key", call.remoteCallId).commit()
                            prefs.edit().putString("call_" + call.id, "Recording uploaded").apply()
                            uploaded++
                        }
                        response.code == 400 || response.code == 409 -> {
                            prefs.edit().putString("review_$key", "Attach this recording manually").apply()
                            prefs.edit().putString("call_" + call.id, "Recording needs attention").apply()
                            review++
                        }
                        response.code == 401 || response.code == 403 -> {
                            prefs.edit().putString("status", "Sign in again or reconnect this device to upload recordings.").apply()
                            return@withLock Result.success()
                        }
                        else -> retry = true
                    }
                }
                if (uploaded >= 10) retry = true
            } ?: throw java.io.IOException("Folder unavailable")
            prefs.edit().putString("status", if (review > 0)
                "Some recordings need manual attachment. Open the matching call."
                else if (retry) "Waiting to upload recordings" else "Recording folder checked").apply()
            if (retry) Result.retry() else Result.success()
        } catch (exc: CancellationException) {
            throw exc
        } catch (_: SecurityException) {
            prefs.edit().putString("status", "Folder access lost. Select the folder again.").apply()
            Result.success()
        } catch (_: Exception) {
            prefs.edit().putString("status", "Could not read or upload recordings. Will retry.").apply()
            Result.retry()
        }
    }

    companion object { private val mutex = Mutex() }
}
