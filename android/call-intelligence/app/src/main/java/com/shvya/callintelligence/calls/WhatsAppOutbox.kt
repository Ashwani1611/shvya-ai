package com.shvya.callintelligence.calls

import android.content.Context
import com.shvya.callintelligence.data.AppDatabase
import com.shvya.callintelligence.data.LocalCall
import com.shvya.callintelligence.net.AuthStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

/** Persists notification completion before asynchronous database work can be interrupted. */
object WhatsAppOutbox {
    private val mutex = Mutex()
    fun encode(call: LocalCall): String = JSONObject()
        .put("event", call.eventUuid).put("log", call.callLogId).put("source", call.sourceCallId)
        .put("phone", call.phoneNumber).put("direction", call.direction).put("status", call.status)
        .put("started", call.startedAt).put("answered", call.answeredAt).put("ended", call.endedAt)
        .put("talk", call.talkDurationSeconds).put("total", call.totalDurationSeconds).toString()

    fun decode(payload: String): LocalCall {
        val data = JSONObject(payload)
        val event = UUID.fromString(data.getString("event")).toString()
        val source = data.getString("source")
        require(source.startsWith("whatsapp:") || source.startsWith("whatsapp_business:"))
        val phone = data.getString("phone")
        require(phone.matches(Regex("\\+?[0-9]{7,15}")))
        val direction = data.getString("direction")
        val status = data.getString("status")
        require(direction in setOf("incoming", "outgoing", "unknown"))
        require(status in setOf("answered", "missed", "unknown"))
        val start = data.getLong("started")
        val end = data.getLong("ended")
        require(start > 0 && end >= start)
        val answer = data.getLong("answered")
        require(answer == 0L || answer in start..end)
        val talk = data.getInt("talk")
        val total = data.getInt("total")
        require(talk >= 0 && total >= talk)
        return LocalCall(
            eventUuid = event, callLogId = data.getLong("log"), sourceCallId = source,
            phoneNumber = phone, rawPhoneNumber = phone, contactName = "",
            direction = direction, status = status, startedAt = start, answeredAt = answer,
            endedAt = end, talkDurationSeconds = talk, totalDurationSeconds = total,
        )
    }

    fun persist(context: Context, account: String, call: LocalCall): Boolean =
        RecorderController.preferences(context, account).edit()
            .putString("whatsapp_final_" + call.eventUuid, encode(call)).commit()

    suspend fun drain(context: Context, account: String) = mutex.withLock {
        val auth = AuthStore(context)
        if (!auth.canTrack() || auth.accountId() != account) return@withLock
        val prefs = RecorderController.preferences(context, account)
        val pending = prefs.all.filterKeys { it.startsWith("whatsapp_final_") }
        val dao = AppDatabase.get(context, account).callDao()
        for ((key, value) in pending) {
            if (!auth.canTrack() || auth.accountId() != account) return@withLock
            val call = (value as? String)?.let { runCatching { decode(it) }.getOrNull() }
            if (call == null) {
                prefs.edit().putString("whatsapp_tracking_status", "save_failed").apply()
                continue
            }
            dao.saveNotificationCall(call)
            if (prefs.getString(key, null) == value) prefs.edit().remove(key).commit()
        }
    }
}
