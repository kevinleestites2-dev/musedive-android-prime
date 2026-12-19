// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Finds the phone's own wireless-debugging ports via mDNS. Ports rotate; pairing does not. */
object AdbDiscovery {

    const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE = "_adb-tls-connect._tcp"

    suspend fun discoverPort(context: Context, serviceType: String, timeoutMs: Long = 12_000): Int? {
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
                    fun finish(port: Int?) {
                        if (!finished) {
                            finished = true
                            if (continuation.isActive) continuation.resume(port)
                        }
                    }
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(regType: String) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = finish(null)
                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    if (info.port > 0) finish(info.port)
                                }
                            })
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
}
