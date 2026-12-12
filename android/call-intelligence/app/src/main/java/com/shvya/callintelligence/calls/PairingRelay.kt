package com.shvya.callintelligence.calls

import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Bounds a third-party pairing handshake by closing its transport at the deadline. */
internal class PairingRelay(host: String, targetPort: Int) : Closeable {
    private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val forwarding = Executors.newFixedThreadPool(3)
    private val deadline = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var client: Socket? = null
    @Volatile private var target: Socket? = null
    @Volatile private var closed = false
    val port: Int get() = listener.localPort

    init {
        listener.soTimeout = 20_000
        deadline.schedule({ close() }, 20, TimeUnit.SECONDS)
        forwarding.execute {
            try {
                val incoming = listener.accept()
                synchronized(this) {
                    if (closed) { incoming.close(); return@execute }
                    client = incoming
                }
                val remote = Socket()
                synchronized(this) {
                    if (closed) { remote.close(); return@execute }
                    target = remote
                }
                remote.connect(InetSocketAddress(host, targetPort), 5_000)
                incoming.soTimeout = 20_000
                remote.soTimeout = 20_000
                forwarding.execute { copy(incoming, remote) }
                copy(remote, incoming)
            } catch (_: Exception) {
                close()
            }
        }
    }

    private fun copy(from: Socket, to: Socket) {
        try {
            from.getInputStream().copyTo(to.getOutputStream())
            to.shutdownOutput()
        } catch (_: Exception) {
            close()
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { listener.close() }
        runCatching { client?.close() }
        runCatching { target?.close() }
        forwarding.shutdownNow()
        deadline.shutdownNow()
    }
}
