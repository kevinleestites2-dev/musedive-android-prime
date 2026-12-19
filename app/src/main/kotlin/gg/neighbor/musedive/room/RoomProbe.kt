// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.KadbPrivateKeyStore
import com.flyfishxu.kadb.shell.AdbShellPacket
import com.flyfishxu.kadb.shell.AdbShellStream
import gg.neighbor.musedive.R
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Muse's room probe: Prime pairs with the phone's own wireless debugging,
 * connects as shell, and asks a shell helper to create and destroy an EMPTY
 * trusted virtual display. No app ever enters the room in the probe.
 */
object RoomProbe {

    const val KEY_PAIRING_CODE = "pairing_code"
    const val NOTIFICATION_ID = 41
    private const val CHANNEL_ID = "room"
    private const val DEVICE_NAME = "MuseDive Prime"

    @Volatile
    private var certConfigured = false

    /** Pairing endpoint found by the listener started at Pair tap, before the dialog. */
    @Volatile
    private var discoveredPairing: AdbDiscovery.Endpoint? = null

    /**
     * Hosts to try, best first: the mDNS-resolved host, this phone's Wi-Fi IP,
     * then loopback. Nubia/RedMagic adbd pairing appears to bind the wlan
     * address only — loopback pairing got ECONNREFUSED with the dialog open,
     * while the connect port answered on loopback.
     */
    private fun candidateHosts(context: Context, discoveredHost: String?): List<String> {
        val hosts = linkedSetOf<String>()
        discoveredHost?.takeIf { it.isNotBlank() }?.let { hosts.add(it) }
        runCatching {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val ip = wifi?.connectionInfo?.ipAddress ?: 0
            if (ip != 0) {
                hosts.add(
                    listOf(ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff)
                        .joinToString("."),
                )
            }
        }
        runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { hosts.add(it) }
                    }
                }
            }
        }
        hosts.add("127.0.0.1")
        return hosts.toList()
    }

    private fun isRefused(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.any {
            it.message?.contains("ECONNREFUSED") == true ||
                it.message?.contains("Connection refused") == true
        }

    private fun configureCert(context: Context) {
        if (certConfigured) return
        synchronized(this) {
            if (certConfigured) return
            val keyFile = File(context.filesDir, "room-adb-key.pem")
            KadbCert.configure(object : KadbPrivateKeyStore {
                override fun readPrivateKeyPem(): ByteArray? =
                    if (keyFile.isFile) keyFile.readBytes().takeIf { it.isNotEmpty() } else null

                override fun writePrivateKeyPemAtomic(privateKeyPem: ByteArray) {
                    val temp = File(context.filesDir, "room-adb-key.pem.tmp")
                    temp.writeBytes(privateKeyPem)
                    if (!temp.renameTo(keyFile)) {
                        keyFile.writeBytes(privateKeyPem)
                        temp.delete()
                    }
                }

                override fun clear() {
                    keyFile.delete()
                }
            })
            certConfigured = true
        }
    }

    /**
     * Reads code and port from typed input: code alone, code and port
     * spaced, IP:port style, or code+port run together (first 6 = code).
     */
    fun parseCodeAndPort(input: String): Pair<String?, Int?> {
        val numbers = Regex("\\d+").findAll(input).map { it.value }.toList()
        val joined = numbers.firstOrNull { it.length in 10..11 }
        val code = numbers.lastOrNull { it.length == 6 } ?: joined?.take(6)
        val port = numbers.firstOrNull { it.length in 4..5 }?.toIntOrNull()
            ?: joined?.drop(6)?.toIntOrNull()
        return code to port
    }

    /**
     * Starts listening for the pairing port and posts the notification as a
     * backup. The main way in is the floating code box (PairingOverlay) —
     * the notification drawer does not act right on Kevin's phone, so a
     * notifications-off state must never block pairing.
     */
    fun startPairing(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null || !manager.areNotificationsEnabled()) {
            discoveredPairing = null
            CoroutineScope(Dispatchers.IO).launch {
                discoveredPairing =
                    AdbDiscovery.discoverEndpoint(context, AdbDiscovery.PAIRING_SERVICE, 180_000)
            }
            RoomProbeState.append("Listening for the pairing port. Type the code in the floating box.")
            return
        }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Muse's room", NotificationManager.IMPORTANCE_HIGH),
        )
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("Code then port")
            .build()
        val replyIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID,
            Intent(context, PairingCodeReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val action = Notification.Action.Builder(null, "Enter pairing code", replyIntent)
            .addRemoteInput(remoteInput)
            .build()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_talk)
            .setContentTitle("Pair Muse's room")
            .setContentText("Type the code, then the port under it")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "In Settings > Developer options > Wireless debugging, tap " +
                        "\"Pair device with pairing code\". Type the code first, " +
                        "then the port shown under it, all together with no space.",
                ),
            )
            .setOngoing(true)
            .addAction(action)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        // Start listening NOW, before the pairing dialog opens: the pairing
        // service is only advertised while that dialog is up, and discovery
        // rounds can be slow on hotel Wi-Fi.
        discoveredPairing = null
        CoroutineScope(Dispatchers.IO).launch {
            discoveredPairing =
                AdbDiscovery.discoverEndpoint(context, AdbDiscovery.PAIRING_SERVICE, 180_000)
            discoveredPairing?.let {
                RoomProbeState.append(
                    "Found the pairing port (${it.port}" +
                        (it.host?.let { h -> " on $h" } ?: "") +
                        "). Type the code in the floating box.",
                )
            }
        }
        RoomProbeState.append(
            "Listening for the pairing port. Now: Wireless debugging > " +
                "\"Pair device with pairing code\", type the code then the port " +
                "under it, together, into the floating box at the bottom.",
        )
    }

    suspend fun pair(context: Context, code: String, portOverride: Int?) {
        if (RoomProbeState.busy.value) return
        RoomProbeState.busy.value = true
        try {
            configureCert(context)
            var endpoint = when {
                portOverride != null -> AdbDiscovery.Endpoint(null, portOverride)
                discoveredPairing != null -> discoveredPairing
                else -> {
                    RoomProbeState.append("Looking for the pairing port...")
                    AdbDiscovery.discoverEndpoint(context, AdbDiscovery.PAIRING_SERVICE, 60_000)
                }
            }
            // Two rounds: if every host refuses, the port may have rotated —
            // rediscover fresh once and retry. A refused connect does not
            // consume the pairing code.
            var lastError: Throwable? = null
            for (round in 1..2) {
                if (endpoint == null) break
                val ep = endpoint
                for (host in candidateHosts(context, ep.host)) {
                    try {
                        RoomProbeState.append("Pairing with this phone at $host:${ep.port}...")
                        Kadb.pair(host, ep.port, code, DEVICE_NAME)
                        RoomProbeState.append(
                            "PAIRED via $host. MuseDive is paired with this phone. Now tap Run room probe.",
                        )
                        return
                    } catch (t: Throwable) {
                        lastError = t
                        RoomProbeState.append("  $host refused/failed: ${describe(t)}")
                        if (!isRefused(t)) throw t
                    }
                }
                if (round == 1) {
                    RoomProbeState.append("All hosts refused. Looking for a fresh pairing port...")
                    endpoint = AdbDiscovery.discoverEndpoint(
                        context, AdbDiscovery.PAIRING_SERVICE, 30_000,
                    ) ?: ep
                }
            }
            if (endpoint == null) {
                RoomProbeState.append(
                    "Pairing BLOCKED: could not find the pairing port. Keep the pairing " +
                        "dialog open, tap Pair again, and type the code then the port " +
                        "shown under it, together with no space.",
                )
            } else {
                RoomProbeState.append("Pairing BLOCKED: ${lastError?.let { describe(it) } ?: "no host answered"}")
                RoomProbeState.append("Keep the pairing dialog open, get a fresh code, and try Pair again.")
            }
        } finally {
            RoomProbeState.busy.value = false
        }
    }

    suspend fun runProbe(context: Context, connectPortOverride: Int?) {
        if (RoomProbeState.busy.value) return
        RoomProbeState.busy.value = true
        var kadb: Kadb? = null
        try {
            configureCert(context)
            val endpoint = if (connectPortOverride != null) {
                AdbDiscovery.Endpoint(null, connectPortOverride)
            } else {
                RoomProbeState.append("Looking for wireless debugging...")
                AdbDiscovery.discoverEndpoint(context, AdbDiscovery.CONNECT_SERVICE)
            }
            if (endpoint == null) {
                RoomProbeState.append(
                    "PROBE BLOCKED: wireless debugging not found. Turn on Wi-Fi and " +
                        "Wireless debugging (Allow on this network), pair first if you " +
                        "have not, then run the probe again. If it still cannot find it, " +
                        "type the connect port from the Wireless debugging screen above.",
                )
                return
            }
            var client: Kadb? = null
            var idOutput: String? = null
            var lastError: Throwable? = null
            for (host in candidateHosts(context, endpoint.host)) {
                try {
                    RoomProbeState.append("Connecting to this phone's shell at $host:${endpoint.port}...")
                    val candidate = Kadb.create(host, endpoint.port)
                    val response = candidate.shell("id")
                    client = candidate
                    kadb = candidate
                    idOutput = response.output
                    break
                } catch (t: Throwable) {
                    lastError = t
                    RoomProbeState.append("  $host failed: ${describe(t)}")
                    if (!isRefused(t)) throw t
                }
            }
            if (client == null || idOutput == null) {
                throw lastError ?: IllegalStateException("no host answered")
            }
            RoomProbeState.append("Shell says: ${idOutput.trim()}")
            if (!idOutput.contains("uid=2000")) {
                RoomProbeState.append("PROBE BLOCKED: shell is not uid 2000, stopping.")
                return
            }
            RoomProbeState.append("Step 2 PASS: Prime is connected as shell (uid 2000).")
            runCatching {
                client.shell("settings put global adb_allowed_connection_time 0")
            }

            val apkPath = context.applicationInfo.sourceDir
            val helperCommand =
                "CLASSPATH=$apkPath app_process /system/bin --nice-name=muse-room-probe " +
                    "gg.neighbor.musedive.room.RoomProbeHelper"

            // Round 1: create the empty room, then destroy it cleanly.
            val first = HelperSession(client.openShell(helperCommand))
            val created = first.awaitRoom()
            first.logLines()
            if (created == null) {
                RoomProbeState.append(
                    "PROBE BLOCKED: the empty room could not be created. " +
                        "The PERM lines above say why. Your main screen was not touched.",
                )
                first.close()
                return
            }
            RoomProbeState.append("Step 4 PASS: empty room created (display $created), main screen untouched.")
            first.send("destroy")
            val destroyed = first.awaitLine("ROOM_DESTROYED", 10_000)
            first.logLines()
            first.close()
            if (destroyed == null) {
                RoomProbeState.append("PROBE BLOCKED: room did not destroy cleanly.")
                return
            }
            RoomProbeState.append("Clean destroy PASS.")

            // Round 2: create again, kill the helper on purpose, verify cleanup.
            val second = HelperSession(client.openShell(helperCommand))
            val createdAgain = second.awaitRoom()
            second.logLines()
            if (createdAgain == null || second.pid == null) {
                RoomProbeState.append("PROBE BLOCKED: second room create failed.")
                second.close()
                return
            }
            RoomProbeState.append("Killing the helper on purpose (pid ${second.pid})...")
            client.shell("kill -9 ${second.pid}")
            val exited = second.awaitExit(10_000)
            second.logLines()
            second.close()
            val leftover = client.shell("dumpsys display | grep -i MusesRoomProbe || true")
            if (exited && leftover.output.isBlank()) {
                RoomProbeState.append("Step 5 PASS: helper killed, room cleaned itself up, nothing left on your screen.")
            } else {
                RoomProbeState.append(
                    "Kill test needs a look: helper exited=$exited, leftover display info: " +
                        leftover.output.trim().ifBlank { "(none)" },
                )
                return
            }
            RoomProbeState.append("")
            RoomProbeState.append("PROBE PASS. This phone can make Muse's room.")
            RoomProbeState.append("Next build puts Calculator in the room first. TikTok stays out until that passes.")
        } catch (t: Throwable) {
            RoomProbeState.append("PROBE BLOCKED: ${describe(t)}")
            RoomProbeState.append("Your main screen and MuseDive hands are untouched.")
        } finally {
            runCatching { kadb?.close() }
            RoomProbeState.busy.value = false
        }
    }

    private fun describe(t: Throwable): String {
        val cause = t.cause ?: t
        return "${cause.javaClass.simpleName}: ${cause.message ?: "no detail"}"
    }

    /** Reads helper stdout/stderr lines on a thread; main flow polls with timeouts. */
    private class HelperSession(private val stream: AdbShellStream) {
        private val lines = LinkedBlockingQueue<String>()
        private val seen = mutableListOf<String>()

        @Volatile
        var pid: Int? = null
            private set

        @Volatile
        private var exited = false

        init {
            thread(name = "room-probe-helper-reader", isDaemon = true) {
                val buffer = StringBuilder()
                try {
                    while (true) {
                        when (val packet = stream.read()) {
                            is AdbShellPacket.StdOut -> buffer.append(String(packet.payload))
                            is AdbShellPacket.StdError -> buffer.append(String(packet.payload))
                            is AdbShellPacket.Exit -> {
                                exited = true
                                break
                            }
                        }
                        var newline = buffer.indexOf("\n")
                        while (newline >= 0) {
                            val line = buffer.substring(0, newline).trim()
                            buffer.delete(0, newline + 1)
                            if (line.isNotEmpty()) lines.put(line)
                            newline = buffer.indexOf("\n")
                        }
                    }
                } catch (t: Throwable) {
                    exited = true
                } finally {
                    val rest = buffer.toString().trim()
                    if (rest.isNotEmpty()) lines.put(rest)
                }
            }
        }

        /** Waits for ROOM_CREATED; returns display id, or null on failure/timeout. */
        fun awaitRoom(timeoutMs: Long = 20_000): Int? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val line = lines.poll(500, TimeUnit.MILLISECONDS) ?: continue
                seen.add(line)
                Regex("HELPER pid=(\\d+)").find(line)?.let { pid = it.groupValues[1].toInt() }
                Regex("ROOM_CREATED id=(\\d+)").find(line)?.let { return it.groupValues[1].toInt() }
                if (line.startsWith("ROOM_CREATE_FAILED")) return null
            }
            return null
        }

        fun awaitLine(prefix: String, timeoutMs: Long): String? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val line = lines.poll(500, TimeUnit.MILLISECONDS) ?: continue
                seen.add(line)
                if (line.startsWith(prefix)) return line
            }
            return null
        }

        fun awaitExit(timeoutMs: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val line = lines.poll(500, TimeUnit.MILLISECONDS)
                if (line != null) seen.add(line)
                if (exited) return true
            }
            return exited
        }

        fun send(line: String) {
            runCatching { stream.write(line + "\n") }
        }

        fun logLines() {
            for (line in seen) RoomProbeState.append("  $line")
            seen.clear()
        }

        fun close() {
            runCatching { stream.close() }
        }
    }
}
