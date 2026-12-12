package com.shvya.callintelligence.calls

import com.shvya.callintelligence.recorder.RecorderAuthentication
import java.io.*
import java.net.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class RecorderAuthenticationTest {
    private fun handshake(clientKey: ByteArray, serverKey: ByteArray): Pair<Boolean, Boolean> {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val server = executor.submit<Boolean> {
                    listener.accept().use { socket ->
                        socket.soTimeout = 2000
                        runCatching { RecorderAuthentication.server(
                            DataInputStream(socket.getInputStream()), DataOutputStream(socket.getOutputStream()), serverKey,
                        ) }.getOrDefault(false)
                    }
                }
                val client = Socket("127.0.0.1", listener.localPort).use { socket ->
                    socket.soTimeout = 2000
                    runCatching { RecorderAuthentication.client(
                        DataInputStream(socket.getInputStream()), DataOutputStream(socket.getOutputStream()), clientKey,
                    ) }.isSuccess
                }
                return client to server.get(3, TimeUnit.SECONDS)
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun authenticatesBothPeers() {
        val key = ByteArray(32) { it.toByte() }
        assertEquals(true to true, handshake(key, key))
    }
    @Test fun rejectsWrongCredential() {
        assertEquals(false to false, handshake(ByteArray(32) { 1 }, ByteArray(32) { 2 }))
    }
}
