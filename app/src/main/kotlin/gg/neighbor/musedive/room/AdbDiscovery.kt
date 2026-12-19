// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Finds the phone's own wireless-debugging ports via mDNS. Ports rotate; pairing does not. */
object AdbDiscovery {

    const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE = "_adb-tls-connect._tcp"

    /** Resolved mDNS endpoint: host matters — adbd may bind wlan only, not loopback. */
    data class Endpoint(val host: String?, val port: Int)

    suspend fun discoverEndpoint(context: Context, serviceType: String, timeoutMs: Long = 60_000): Endpoint? {
        // Hotel Wi-Fi / AP isolation can swallow the first mDNS rounds; retry
        // discovery in rounds instead of one short listen.
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            val endpoint = discoverOnce(context, serviceType, minOf(remaining, 20_000))
            if (endpoint != null) return endpoint
            delay(1_000) // let NSD fully stop before the next round
        }
    }

    private suspend fun discoverOnce(context: Context, serviceType: String, timeoutMs: Long): Endpoint? {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("muse-room-probe")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
        try {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    val nsd = context.getSystemService(NsdManager::class.java)
                    if (nsd == null) {
                        continuation.resume(null)
                        return@suspendCancellableCoroutine
                    }
                    var finished = false
                    fun finish(endpoint: Endpoint?) {
                        if (!finished) {
                            finished = true
                            if (continuation.isActive) continuation.resume(endpoint)
                        }
                    }
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(regType: String) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = finish(null)
                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                            resolveWithRetry(nsd, serviceInfo, 0, ::finish)
                        }
                    }
                    continuation.invokeOnCancellation {
                        runCatching { nsd.stopServiceDiscovery(listener) }
                    }
                    try {
                        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                    } catch (t: Throwable) {
                        finish(null)
                    }
                }
            }
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    private fun resolveWithRetry(
        nsd: NsdManager,
        serviceInfo: NsdServiceInfo,
        attempt: Int,
        finish: (Endpoint?) -> Unit,
    ) {
        @Suppress("DEPRECATION")
        nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                // Resolve fails transiently (already-active, timeout); retry.
                if (attempt < 5) {
                    Handler(Looper.getMainLooper()).postDelayed(
                        { resolveWithRetry(nsd, serviceInfo, attempt + 1, finish) },
                        700,
                    )
                }
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                if (info.port > 0) {
                    @Suppress("DEPRECATION")
                    val host = info.host?.hostAddress
                        ?: if (Build.VERSION.SDK_INT >= 34) {
                            info.hostAddresses.firstOrNull()?.hostAddress
                        } else {
                            null
                        }
                    finish(Endpoint(host, info.port))
                }
            }
        })
    }
}
