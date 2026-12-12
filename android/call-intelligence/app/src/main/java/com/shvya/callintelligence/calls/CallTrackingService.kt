package com.shvya.callintelligence.calls

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.shvya.callintelligence.R
import com.shvya.callintelligence.net.AuthStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive

class CallTrackingService : Service() {
    private val recorderScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )
    private var recorderAccount: String? = null
    override fun onCreate() {
        super.onCreate()
        recorderAccount = AuthStore(this).accountId()
        createChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("SHVYA Call Intelligence")
            .setContentText(
                AuthStore(this).accountId()?.let { account ->
                    if (RecorderController.preferences(this, account).getBoolean("enabled", false))
                        "Call tracking, paired recording and CRM sync are active"
                    else "Call capture and CRM sync are active"
                } ?: "Call capture and CRM sync are active"
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        if (AuthStore(this).canTrack()) TrackingScheduler.scheduleRecurring(this)
        else stopSelf()
        recorderScope.launch {
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                val auth = AuthStore(this@CallTrackingService)
                val account = auth.accountId()
                if (auth.canTrack() && account != null) {
                    try {
                        RecorderController.recover(this@CallTrackingService, account)
                        RecorderEvents.collect(this@CallTrackingService)
                    } catch (exc: kotlinx.coroutines.CancellationException) {
                        throw exc
                    } catch (_: Exception) {
                        // Retry on the next visible-service heartbeat.
                    }
                }
                kotlinx.coroutines.delay(30_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AuthStore(this).canTrack()) {
            stopSelf()
            return START_NOT_STICKY
        }
        TrackingScheduler.enqueueSync(this)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TrackingScheduler.enqueueReconcile(this)
        TrackingScheduler.enqueueSync(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        recorderScope.cancel()
        val account = recorderAccount
        if (account != null) {
            Thread {
                runCatching { RecorderController.exchange(this, account, "shutdown") { it.readUTF() } }
            }.start()
        }
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        recorderAccount?.let { account ->
            RecorderController.preferences(this, account).edit()
                .putString("status", "background_service_paused").apply()
        }
        stopSelf()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tracking_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.tracking_channel_description)
            }
        )
    }

    companion object {
        private const val CHANNEL_ID = "shvya_call_tracking"
        private const val NOTIFICATION_ID = 4101
    }
}
