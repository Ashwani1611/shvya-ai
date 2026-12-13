package com.shvya.callintelligence.calls

import android.os.Build
import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.security.KeyFactory
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.security.SecureRandom
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.Date
import java.util.concurrent.TimeUnit

/** Pairs only with this phone. It never discovers or selects another phone on Wi-Fi. */
object WirelessPairing {
    private val mutex = Mutex()
    fun status(context: Context): String = context.getSharedPreferences(
        "shvya_pairing_status", Context.MODE_PRIVATE,
    ).getString("status", "not_paired").orEmpty()

    private class Connection(context: Context) : AbsAdbConnectionManager() {
        private val identity = EncryptedSharedPreferences.create(
            context, "shvya_adb_identity",
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        private val identityKey: PrivateKey
        private val identityCertificate: Certificate

        init {
            val savedKey = identity.getString("key", null)
            val savedCert = identity.getString("cert", null)
            if (savedKey != null && savedCert != null) {
                identityKey = KeyFactory.getInstance("RSA").generatePrivate(
                    PKCS8EncodedKeySpec(Base64.decode(savedKey, Base64.NO_WRAP)),
                )
                identityCertificate = CertificateFactory.getInstance("X.509").generateCertificate(
                    Base64.decode(savedCert, Base64.NO_WRAP).inputStream(),
                )
            } else {
                check(savedKey == null && savedCert == null) { "Pairing identity is incomplete." }
                val generator = KeyPairGenerator.getInstance("RSA")
                generator.initialize(2048, SecureRandom())
                val pair = generator.generateKeyPair()
                val subject = X500Name("CN=Shvya Call Intelligence")
                val builder = JcaX509v3CertificateBuilder(
                    subject, BigInteger(128, SecureRandom()).add(BigInteger.ONE),
                    Date(System.currentTimeMillis() - 86_400_000L),
                    Date(System.currentTimeMillis() + 315_360_000_000L), subject, pair.public,
                )
                val encoded = builder.build(
                    JcaContentSignerBuilder("SHA256withRSA").build(pair.private),
                ).encoded
                identityKey = pair.private
                identityCertificate = CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream())
                check(identity.edit()
                    .putString("key", Base64.encodeToString(identityKey.encoded, Base64.NO_WRAP))
                    .putString("cert", Base64.encodeToString(encoded, Base64.NO_WRAP))
                    .commit()) { "Could not save pairing identity." }
            }
            setApi(Build.VERSION.SDK_INT)
            setTimeout(15, TimeUnit.SECONDS)
        }

        override fun getPrivateKey(): PrivateKey = identityKey
        override fun getCertificate(): Certificate = identityCertificate
        override fun getDeviceName(): String = "Shvya Call Intelligence"
    }

    suspend fun pairPhone(context: Context, host: String, pairingPort: Int, code: String, connectionPort: Int = 0): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                require(Build.VERSION.SDK_INT >= 30) { "Wireless pairing requires Android 11 or later." }
                require(pairingPort in 1..65535 && connectionPort in 0..65535) { "Enter valid ports." }
                require(code.matches(Regex("[0-9]{6}"))) { "Enter the six-digit pairing code." }
                require(host.matches(Regex("[0-9a-fA-F:.]+"))) { "Enter this phone's numeric IP address." }
                val address = InetAddress.getByName(host)
                val local = address.isLoopbackAddress ||
                    NetworkInterface.getNetworkInterfaces().toList().any { network ->
                        network.inetAddresses.toList().any { it == address }
                    }
                require(local) { "Pairing must use this phone's own address." }
                val state = context.getSharedPreferences("shvya_pairing_status", Context.MODE_PRIVATE)
                state.edit().putString("status", "pairing").apply()
                try {
                    Connection(context.applicationContext).use { connection ->
                        PairingRelay(host, pairingPort).use { relay ->
                            check(connection.pair("127.0.0.1", relay.port, code)) {
                                "Pairing was declined. Keep the pairing-code dialog open and use its current code."
                            }
                        }
                    }
                    // Pairing and connecting use different ports. Preserve successful pairing
                    // even when mDNS is unavailable, so manual connection never needs a new PIN.
                    state.edit().putString("status", "paired_connection_required").putString("paired_host", host).apply()
                    connectPairedPhoneLocked(context, host, connectionPort)
                } catch (exc: kotlinx.coroutines.CancellationException) {
                    state.edit().putString("status", "cancelled").apply()
                    throw exc
                } catch (exc: Exception) {
                    if (state.getString("status", "") != "paired_connection_required") {
                        state.edit().putString("status", "pairing_failed").apply()
                    }
                    throw exc
                }
            }
        }

    suspend fun connectPairedPhone(context: Context, host: String, port: Int): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock { connectPairedPhoneLocked(context, host, port) }
        }

    private suspend fun connectPairedPhoneLocked(context: Context, host: String, port: Int): Boolean {
        val endpoint = if (port == 0) {
            try { LocalAdbDiscovery.discover(context) }
            catch (exc: kotlinx.coroutines.CancellationException) { throw exc }
            catch (_: java.io.IOException) { return false }
        } else {
            require(port in 1..65535) { "Enter a valid connection port." }
            val address = InetAddress.getByName(host)
            require(address.isLoopbackAddress || NetworkInterface.getNetworkInterfaces().toList()
                .any { network -> network.inetAddresses.toList().any { it == address } }) {
                "Connect only to this phone's own IP address."
            }
            host to port
        }
        val connected = try {
            Connection(context.applicationContext).use { it.connect(endpoint.first, endpoint.second) }
        } catch (_: java.io.IOException) { false }
        if (!connected) return false
        val account = com.shvya.callintelligence.net.AuthStore(context).accountId()
        if (account != null) {
            RecorderController.initialize(context, account)
            check(RecorderController.preferences(context, account).edit()
                .putString("host", endpoint.first).putInt("connection_port", endpoint.second).commit())
        }
        context.getSharedPreferences("shvya_pairing_status", Context.MODE_PRIVATE)
            .edit().putString("status", "paired").apply()
        return true
    }

    suspend fun startRecorder(context: Context, account: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val prefs = RecorderController.preferences(context, account)
            check(prefs.getBoolean("enabled", false)) { "Enable recording first" }
            val host = prefs.getString("host", "").orEmpty()
            val port = prefs.getInt("connection_port", 0)
            val address = InetAddress.getByName(host)
            require(address.isLoopbackAddress || NetworkInterface.getNetworkInterfaces().toList()
                .any { network -> network.inetAddresses.toList().any { it == address } })
            val token = prefs.getString("token", "").orEmpty()
            val recorderPort = prefs.getInt("port", 0)
            require(token.matches(Regex("[a-f0-9]{64}")) && recorderPort in 1024..65535)
            val apk = context.applicationInfo.sourceDir
            val quotedApk = "'" + apk.replace("'", "'\\''") + "'"
            Connection(context.applicationContext).use { connection ->
                val connected = try { connection.connect(host, port) } catch (_: java.io.IOException) { false }
                if (!connected) {
                    connection.disconnect()
                    val discovered = LocalAdbDiscovery.discover(context)
                    check(connection.connect(discovered.first, discovered.second)) {
                        "Enable Wireless debugging and reconnect this phone."
                    }
                    prefs.edit().putString("host", discovered.first)
                        .putInt("connection_port", discovered.second).commit()
                }
                val command = "CLASSPATH=$quotedApk nohup app_process / " +
                    "com.shvya.callintelligence.recorder.RecorderDaemon $recorderPort $token " +
                    "> /dev/null 2>&1 < /dev/null &"
                connection.openStream("shell:$command").use { stream ->
                    stream.openInputStream().use { input ->
                        val buffer = ByteArray(256)
                        while (input.read(buffer) >= 0) { /* Wait for the launch shell to exit. */ }
                    }
                }
            }
        }
    }
}
