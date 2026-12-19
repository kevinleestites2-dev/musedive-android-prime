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
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.KadbPrivateKeyStore
import com.flyfishxu.kadb.shell.AdbShellPacket
import com.flyfishxu.kadb.shell.AdbShellStream
import gg.neighbor.musedive.R
import java.io.File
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
    private const val HOST = "127.0.0.1"
    private const val DEVICE_NAME = "MuseDive Prime"

    @Volatile
    private var certConfigured = false

    /** Pairing port found by the listener started at Pair tap, before the dialog. */
    @Volatile
    private var discoveredPairingPort: Int? = null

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
            discoveredPairingPort = null
            CoroutineScope(Dispatchers.IO).launch {
                discoveredPairingPort =
                    AdbDiscovery.discoverPort(context, AdbDiscovery.PAIRING_SERVICE, 180_000)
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
        discoveredPairingPort = null
        CoroutineScope(Dispatchers.IO).launch {
            discoveredPairingPort =
                AdbDiscovery.discoverPort(context, AdbDiscovery.PAIRING_SERVICE, 180_000)
            discoveredPairingPort?.let {
                RoomProbeState.append("Found the pairing port ($it). Type the code in the floating box.")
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
            val port = portOverride ?: discoveredPairingPort ?: run {
                RoomProbeState.append("Looking for the pairing port...")
                AdbDiscovery.discoverPort(context, AdbDiscovery.PAIRING_SERVICE, 60_000)
            }
            if (port == null) {
                RoomProbeState.append(
                    "Pairing BLOCKED: could not find the pairing port. Keep the pairing " +
                        "dialog open, tap Pair again, and type the code then the port " +
                        "shown under it, together with no space.",
                )
                return
            }
            RoomProbeState.append("Pairing with this phone on port $port...")
            Kadb.pair(HOST, port, code, DEVICE_NAME)
            RoomProbeState.append("PAIRED. MuseDive is paired with this phone. Now tap Run room probe.")
        } catch (t: Throwable) {
            RoomProbeState.append("Pairing BLOCKED: ${describe(t)}")
            RoomProbeState.append("Keep the pairing dialog open, get a fresh code, and try Pair again.")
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
            val port = connectPortOverride ?: run {
                RoomProbeState.append("Looking for wireless debugging...")
                AdbDiscovery.discoverPort(context, AdbDiscovery.CONNECT_SERVICE)
            }
            if (port == null) {
                RoomProbeState.append(
                    "PROBE BLOCKED: wireless debugging not found. Turn on Wi-Fi and " +
                        "Wireless debugging (Allow on this network), pair first if you " +
                        "have not, then run the probe again. If it still cannot find it, " +
                        "type the connect port from the Wireless debugging screen above.",
                )
                return
            }
            RoomProbeState.append("Connecting to this phone's shell on port $port...")
            val client = Kadb.create(HOST, port)
            kadb = client
            val id = client.shell("id")
            RoomProbeState.append("Shell says: ${id.output.trim()}")
            if (!id.output.contains("uid=2000")) {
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
