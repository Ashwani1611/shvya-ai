package com.shvya.callintelligence.calls

import android.app.Notification
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.shvya.callintelligence.data.AccountStoragePolicy
import com.shvya.callintelligence.data.LocalCall
import com.shvya.callintelligence.net.AuthStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID
import org.json.JSONObject

class WhatsAppCallListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        connected = true
        activeNotifications?.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        connected = false
        recover(applicationContext)
    }

    override fun onDestroy() {
        connected = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(notification: StatusBarNotification) {
        val source = sourceFor(notification.packageName) ?: return
        val item = notification.notification
        if (item.category == Notification.CATEGORY_CALL &&
            item.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            trackLifecycle(notification, source)
            return
        }
        if (item.category != Notification.CATEGORY_MISSED_CALL ||
            item.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val auth = AuthStore(applicationContext)
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return
        if (!auth.canTrack() || !enabled(applicationContext, account)) return
        val phone = callerPhone(item) ?: return
        val time = notification.postTime
        if (time <= 0) return
        val identity = UUID.nameUUIDFromBytes(
            "$account:$source:${notification.key}:$time".toByteArray(Charsets.UTF_8)
        )
        val pending = RecorderController.preferences(applicationContext, account)
        val previous = pending.getString("whatsapp_active_$source", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { it.optString("phone") == phone && time - it.optLong("updated") in 0..120_000 &&
                it.optLong("answered") == 0L }
        val stableId = previous?.optString("id")?.takeIf { it.isNotBlank() } ?: identity.toString()
        val call = LocalCall(
            eventUuid = UUID.nameUUIDFromBytes("$stableId:missed".toByteArray(Charsets.UTF_8)).toString(),
            callLogId = UUID.fromString(stableId).leastSignificantBits or Long.MIN_VALUE,
            sourceCallId = "$source:$stableId",
            phoneNumber = phone,
            rawPhoneNumber = phone,
            contactName = "",
            direction = "incoming",
            status = "missed",
            startedAt = previous?.optLong("started") ?: time,
            endedAt = time,
        )
        if (!WhatsAppOutbox.persist(applicationContext, account, call)) return
        scope.launch {
            try {
                if (auth.readSession().generation != session.generation ||
                    !auth.canTrack() || !enabled(applicationContext, account)) return@launch
                WhatsAppOutbox.drain(applicationContext, account)
                TrackingScheduler.enqueueSync(applicationContext)
            } catch (exc: CancellationException) {
                throw exc
            } catch (exc: Exception) {
                Log.w("ShvyaCallListener", "Could not enqueue missed-call event: ${exc.javaClass.simpleName}")
            }
        }
    }

    private fun trackLifecycle(notification: StatusBarNotification, source: String) {
        val auth = AuthStore(applicationContext)
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return
        if (!auth.canTrack() || !enabled(applicationContext, account)) return
        val prefs = RecorderController.preferences(applicationContext, account)
        val phone = callerPhone(notification.notification)
        if (phone == null) {
            prefs.edit().putString("whatsapp_tracking_status", "caller_number_unavailable").apply()
            return
        }
        val now = System.currentTimeMillis()
        val extras = notification.notification.extras
        // AndroidX CallStyle uses the same extra on older Android releases.
        val type = extras.getInt("android.callType", 0)
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val timed = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) &&
            !extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val previous = prefs.getString("whatsapp_active_$source", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { it.optString("phone") == phone && !it.optBoolean("finished") &&
                now - it.optLong("updated") in 0..14_400_000 }
        val id = previous?.optString("id") ?: UUID.nameUUIDFromBytes(
            "$account:$source:${notification.key}:${notification.postTime}".toByteArray(Charsets.UTF_8)
        ).toString()
        val direction = WhatsAppCallEvidence.direction(previous?.optString("direction"), type, text)
        val priorAnswer = previous?.optLong("answered") ?: 0L
        val timer = notification.notification.`when`
        val answered = WhatsAppCallEvidence.answeredAt(priorAnswer, type,
            previous?.optString("direction") == "incoming", timed, timer, now)
        val state = JSONObject().put("id", id).put("phone", phone).put("key", notification.key)
            .put("generation", session.generation).put("source", source).put("direction", direction)
            .put("started", minOf(previous?.optLong("started") ?: notification.postTime,
                if (answered > 0) answered else notification.postTime))
            .put("answered", answered).put("updated", now).put("finished", false)
        if (!prefs.edit().putString("whatsapp_active_$source", state.toString()).commit()) return
        prefs.edit().putString("whatsapp_tracking_status",
            if (direction == "unknown") "direction_unavailable" else "tracking").apply()
        if (answered > 0) RecorderEvents.start(
            applicationContext, id, source, "$source:$id",
        )
    }

    override fun onNotificationRemoved(notification: StatusBarNotification, ranking: RankingMap, reason: Int) {
        val source = sourceFor(notification.packageName) ?: return
        val auth = AuthStore(applicationContext)
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return
        val prefs = RecorderController.preferences(applicationContext, account)
        val state = prefs.getString("whatsapp_active_$source", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        if (state.optString("key") != notification.key || state.optBoolean("finished") ||
            state.optString("generation") != session.generation) return
        val id = state.getString("id")
        RecorderEvents.stop(applicationContext, id)
        if (reason !in setOf(REASON_APP_CANCEL, REASON_APP_CANCEL_ALL)) {
            prefs.edit().putString("whatsapp_tracking_status", "call_end_unavailable").apply()
            return
        }
        if (!auth.canTrack() || !enabled(applicationContext, account)) return
        val end = System.currentTimeMillis()
        val start = state.getLong("started").coerceAtMost(end)
        val answer = state.optLong("answered")
        val talk = if (answer > 0 && answer <= end) ((end - answer) / 1000).toInt() else 0
        val call = LocalCall(
            eventUuid = id, callLogId = UUID.fromString(id).leastSignificantBits or Long.MIN_VALUE,
            sourceCallId = "$source:$id", phoneNumber = state.getString("phone"),
            rawPhoneNumber = state.getString("phone"), contactName = "",
            direction = state.getString("direction"), status = if (answer > 0) "answered" else "unknown",
            startedAt = start, answeredAt = answer, endedAt = end,
            talkDurationSeconds = talk, totalDurationSeconds = ((end - start) / 1000).toInt(),
        )
        if (!WhatsAppOutbox.persist(applicationContext, account, call)) return
        scope.launch {
            try {
                if (auth.readSession().generation != session.generation) return@launch
                WhatsAppOutbox.drain(applicationContext, account)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val current = prefs.getString("whatsapp_active_$source", null)
                        ?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (current?.optString("id") == id) {
                        state.put("finished", true).put("updated", end)
                        prefs.edit().putString("whatsapp_active_$source", state.toString()).apply()
                    }
                }
                TrackingScheduler.enqueueSync(applicationContext)
            } catch (exc: CancellationException) {
                throw exc
            } catch (_: Exception) {
                prefs.edit().putString("whatsapp_tracking_status", "save_failed").apply()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun callerPhone(notification: Notification): String? {
        val extras = notification.extras
        val people = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val entries = extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST)
            entries.orEmpty().mapNotNull { it.uri }
        } else {
            emptyList()
        }
        val callPerson = if (Build.VERSION.SDK_INT >= 31) {
            extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.uri
        } else null
        val candidates = people + extras.getStringArray(Notification.EXTRA_PEOPLE).orEmpty() + listOfNotNull(callPerson)
        val callers = candidates.mapNotNull { handle ->
            val uri = Uri.parse(handle)
            uri.schemeSpecificPart?.takeIf { uri.scheme == "tel" }?.let { WhatsAppCallEvidence.phone(it) }
        }.distinct()
        if (callers.isNotEmpty()) return callers.singleOrNull()
        return extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { WhatsAppCallEvidence.phone(it) }
    }

    companion object {
        @Volatile private var connected = false

        private fun sourceFor(packageName: String): String? = when (packageName) {
            "com.whatsapp" -> "whatsapp"
            "com.whatsapp.w4b" -> "whatsapp_business"
            else -> null
        }

        private fun preferences(context: Context, accountId: String) =
            context.getSharedPreferences(
                "shvya_whatsapp_" + AccountStoragePolicy.accountKey(accountId),
                Context.MODE_PRIVATE,
            )

        fun enabled(context: Context, accountId: String) =
            preferences(context, accountId).getBoolean("enabled", true)

        fun setEnabled(context: Context, accountId: String, enabled: Boolean) {
            preferences(context, accountId).edit().putBoolean("enabled", enabled).apply()
            if (enabled) recover(context)
        }

        fun hasAccess(context: Context): Boolean {
            val component = ComponentName(context, WhatsAppCallListener::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                return context.getSystemService(NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(component)
            }
            return context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }

        fun status(context: Context): String {
            val account = AuthStore(context).accountId() ?: return "off"
            if (!enabled(context, account)) return "off"
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                context.getSystemService(ActivityManager::class.java).isLowRamDevice) {
                return "unsupported"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                context.getSystemService(UserManager::class.java).isManagedProfile) {
                return "work_profile"
            }
            if (!hasAccess(context)) return "permission_required"
            return if (connected) "active" else "paused"
        }

        fun recover(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && status(context) == "paused") {
                try {
                    requestRebind(ComponentName(context, WhatsAppCallListener::class.java))
                } catch (exc: SecurityException) {
                    Log.w("ShvyaCallListener", "Notification access changed during reconnect")
                }
            }
        }
    }
}
