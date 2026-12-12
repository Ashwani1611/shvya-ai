package com.shvya.callintelligence.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.shvya.callintelligence.net.AuthStore
import com.shvya.callintelligence.workers.CallerContextWorker
import com.shvya.callintelligence.workers.ReconcileWorker
import java.util.concurrent.TimeUnit

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val auth = AuthStore(context)
        if (!auth.canTrack()) return
        val session = auth.readSession()
        val accountId = auth.accountId(session) ?: return
        val phoneState = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val state = TrackingState(context, accountId, session.generation)
        if (phoneState == state.lastPhoneState) return

        val now = System.currentTimeMillis()
        when (phoneState) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                state.ringingAt = now
                state.offhookAt = 0L
                val incoming = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
                if (incoming.isNotBlank()) {
                    val network = Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                    WorkManager.getInstance(context).enqueue(
                        OneTimeWorkRequestBuilder<CallerContextWorker>()
                            .setConstraints(network)
                            .setInputData(workDataOf("phone" to incoming, "session_generation" to session.generation))
                            .build()
                    )
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                state.offhookAt = now
                val recording = java.util.UUID.randomUUID().toString()
                state.recordingId = recording
                RecorderEvents.start(context, recording, "android_sim")
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                if (state.recordingId.isNotBlank()) RecorderEvents.stop(context, state.recordingId)
                val ringAt = state.ringingAt
                val offhookAt = state.offhookAt
                val ringMillis = when {
                    ringAt <= 0L -> 0L
                    offhookAt > ringAt -> offhookAt - ringAt
                    now > ringAt -> now - ringAt
                    else -> 0L
                }
                val request = OneTimeWorkRequestBuilder<ReconcileWorker>()
                    .setInitialDelay(1500, TimeUnit.MILLISECONDS)
                    .setInputData(
                        workDataOf(
                            "session_generation" to session.generation,
                            "session_ended_at" to now,
                            "session_offhook_at" to offhookAt,
                            "session_ring_ms" to ringMillis,
                        )
                    )
                    .build()
                WorkManager.getInstance(context).enqueue(request)
                state.clearSession()
            }
        }
        state.lastPhoneState = phoneState
    }
}
