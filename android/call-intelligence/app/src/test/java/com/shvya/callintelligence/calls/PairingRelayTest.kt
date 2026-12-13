package com.shvya.callintelligence.calls

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingRelayTest {
    @Test fun forwardsBytesInBothDirections() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val response = executor.submit<Int> {
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val received = socket.getInputStream().read()
                        socket.getOutputStream().write(received + 1)
                        received
                    }
                }
                PairingRelay("127.0.0.1", server.localPort).use { relay ->
                    Socket("127.0.0.1", relay.port).use { client ->
                        client.soTimeout = 3_000
                        client.getOutputStream().write(41)
                        assertEquals(42, client.getInputStream().read())
                    }
                }
                assertEquals(41, response.get(3, TimeUnit.SECONDS))
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test fun closingRelayUnblocksPendingHandshakeAndIsIdempotent() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val relay = PairingRelay("127.0.0.1", server.localPort)
            Socket("127.0.0.1", relay.port).use { client ->
                client.soTimeout = 3_000
                relay.close()
                relay.close()
                val result = runCatching { client.getInputStream().read() }
                assertTrue(result.isFailure || result.getOrNull() == -1)
            }
        }
    }
}
