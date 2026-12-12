package com.shvya.callintelligence.calls

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.shvya.callintelligence.data.AccountStoragePolicy
import com.shvya.callintelligence.net.AuthStore
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object RecorderController {
    private val recovery = Mutex()
    fun preferences(context: Context, account: String) = EncryptedSharedPreferences.create(
        context, "shvya_recorder_" + AccountStoragePolicy.accountKey(account),
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun initialize(context: Context, account: String) {
        val prefs = preferences(context, account)
        if (!prefs.contains("token")) {
            val token = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val port = ServerSocket(0).use { it.localPort }
            check(prefs.edit().putString("token", token).putInt("port", port).commit())
        }
    }

    fun <T> exchange(context: Context, account: String, command: String, id: String? = null,
        read: (DataInputStream) -> T): T {
        val prefs = preferences(context, account)
        val port = prefs.getInt("port", 0)
        check(port in 1024..65535) { "Recorder is not configured" }
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2000)
            socket.soTimeout = 10_000
            val output = DataOutputStream(socket.getOutputStream())
            val input = DataInputStream(socket.getInputStream())
            com.shvya.callintelligence.recorder.RecorderAuthentication.client(input, output,
                prefs.getString("token", "").orEmpty().toByteArray(Charsets.US_ASCII))
            output.writeUTF(command)
            if (id != null) output.writeUTF(id)
            output.flush()
            return read(input)
        }
    }

    suspend fun recover(context: Context, account: String): Boolean = recovery.withLock {
        val auth = AuthStore(context)
        if (!auth.canTrack() || auth.accountId() != account) return@withLock false
        val prefs = preferences(context, account)
        if (!prefs.getBoolean("enabled", false)) return@withLock false
        try {
            val state = exchange(context, account, "status") { it.readUTF() }
            prefs.edit().putString("status", state).apply()
            true
        } catch (_: java.io.IOException) {
            try {
                WirelessPairing.startRecorder(context, account)
                // app_process initialization can outlast the launch shell.
                var ready: String? = null
                for (attempt in 1..5) {
                    try {
                        ready = exchange(context, account, "status") { it.readUTF() }
                        break
                    } catch (_: java.io.IOException) {
                        kotlinx.coroutines.delay(200)
                    }
                }
                val state = ready ?: throw java.io.IOException("Recorder did not become ready")
                prefs.edit().putString("status", state).apply()
                true
            } catch (exc: kotlinx.coroutines.CancellationException) {
                throw exc
            } catch (_: Exception) {
                prefs.edit().putString("status", "reconnect_required").apply()
                false
            }
        }
    }
}
