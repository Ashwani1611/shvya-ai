package com.shvya.callintelligence.calls

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Restricts mDNS recovery to an interface address belonging to this phone. */
object LocalAdbDiscovery {
    @Suppress("DEPRECATION")
    suspend fun discover(context: Context): Pair<String, Int> = withTimeoutOrNull(8000) {
        suspendCancellableCoroutine { continuation ->
            val manager = context.getSystemService(NsdManager::class.java)
            val addresses = NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
            val queue = ConcurrentLinkedQueue<NsdServiceInfo>()
            val resolving = AtomicBoolean(false)
            val closed = AtomicBoolean(false)
            lateinit var listener: NsdManager.DiscoveryListener

            fun close() {
                if (closed.compareAndSet(false, true)) {
                    runCatching { manager.stopServiceDiscovery(listener) }
                }
            }
            fun own(address: InetAddress) = address.isLoopbackAddress ||
                addresses.any { it.address.contentEquals(address.address) }

            fun next() {
                if (closed.get() || !resolving.compareAndSet(false, true)) return
                val service = queue.poll()
                if (service == null) { resolving.set(false); return }
                try {
                    manager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                            resolving.set(false)
                            next()
                        }
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val address = info.host
                            if (!closed.get() && address != null && own(address) && info.port in 1..65535) {
                                close()
                                if (continuation.isActive) continuation.resume(address.hostAddress.orEmpty() to info.port)
                            } else {
                                resolving.set(false)
                                next()
                            }
                        }
                    })
                } catch (_: Exception) {
                    resolving.set(false)
                    next()
                }
            }

            listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (!closed.get()) { queue.add(info); next() }
                }
                override fun onStartDiscoveryFailed(type: String, error: Int) { close() }
                override fun onStopDiscoveryFailed(type: String, error: Int) {}
            }
            continuation.invokeOnCancellation { close() }
            try {
                manager.discoverServices("_adb-tls-connect._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) { close() }
        }
    } ?: throw java.io.IOException("This phone's Wireless debugging service could not be found.")
}
