package com.shvya.callintelligence.calls

import android.content.Context
import androidx.work.*
import com.shvya.callintelligence.net.AuthStore
import com.shvya.callintelligence.workers.RecorderCollectionWorker
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.TimeUnit

object RecorderEvents {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = kotlinx.coroutines.channels.Channel<() -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    init {
        scope.launch {
            for (command in commands) {
                try { command() } catch (_: Exception) { /* Keep processing later call events. */ }
            }
        }
    }
    fun start(context: Context, id: String, source: String, sourceCallId: String = "") {
        val app = context.applicationContext
        val auth = AuthStore(app)
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return
        val prefs = RecorderController.preferences(app, account)
        if (!auth.canTrack() || !prefs.getBoolean("enabled", false)) return
        UUID.fromString(id)
        commands.trySend command@{
            if (auth.readSession().generation != session.generation) return@command
            if (!prefs.edit().putString("owner_$id", session.generation)
                .putString("source_$id", source).putString("call_$id", sourceCallId).commit()) return@command
            try {
                val state = RecorderController.exchange(app, account, "start", id) { it.readUTF() }
                prefs.edit().putString("status", state).apply()
                if (state != "recording") {
                    prefs.edit().remove("owner_$id").remove("source_$id").remove("call_$id").apply()
                }
            } catch (_: Exception) {
                prefs.edit().putString("status", "reconnect_required").apply()
            }
        }
    }

    fun stop(context: Context, id: String) {
        val app = context.applicationContext
        val auth = AuthStore(app)
        val account = auth.accountId() ?: return
        if (!RecorderController.preferences(app, account).getBoolean("enabled", false)) return
        commands.trySend {
            try {
                val state = RecorderController.exchange(app, account, "stop", id) { it.readUTF() }
                RecorderController.preferences(app, account).edit().putString("status", state).apply()
            } catch (_: Exception) {
                RecorderController.preferences(app, account).edit().putString("status", "reconnect_required").apply()
            } finally {
                collect(app)
            }
        }
    }

    fun collect(context: Context, userRequested: Boolean = false) {
        if (!AuthStore(context).canTrack()) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            "shvya-recorder-collect", if (userRequested) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RecorderCollectionWorker>()
                .setInitialDelay(3, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }
}
