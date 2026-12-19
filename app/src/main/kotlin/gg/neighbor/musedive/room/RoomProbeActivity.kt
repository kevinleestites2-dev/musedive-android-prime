// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Muse's room probe screen. Plain language, screenshot-friendly.
 * Probe ceiling: pair, connect as shell, check permissions, create and
 * destroy an EMPTY hidden room, kill-test the helper. No app enters the room.
 */
class RoomProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        setContent {
            MaterialTheme {
                val log by RoomProbeState.log.collectAsState()
                val busy by RoomProbeState.busy.collectAsState()
                var connectPort by remember { mutableStateOf("") }
                var pairingInput by remember { mutableStateOf("") }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Muse's room probe", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "This checks if your phone will let Muse have a hidden second screen. " +
                            "Nothing opens in the room yet, and your main screen stays yours.",
                    )
                    Button(
                        onClick = {
                            runCatching {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }.onFailure {
                                runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("1. Open Developer options (wireless debugging)") }
                    Button(
                        onClick = {
                            val activity = this@RoomProbeActivity
                            if (PairingOverlay.canShow(activity)) {
                                RoomProbe.startPairing(activity)
                                PairingOverlay.show(activity)
                                runCatching {
                                    activity.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                                    )
                                }
                            } else {
                                RoomProbeState.append(
                                    "One toggle first, once: turn ON \"Allow display over other apps\" " +
                                        "for Muse Room, come back, tap Pair again. That lets the code " +
                                        "box float over the pairing dialog — no notification drawer.",
                                )
                                runCatching {
                                    activity.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:" + activity.packageName),
                                        ),
                                    )
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("2. Pair Muse's room") }
                    Text(
                        "Tapping Pair opens Developer options with a code box floating at the bottom. " +
                            "Wireless debugging > \"Pair device with pairing code\", then type the code " +
                            "then the port under it, together, into the floating box. No drawer.",
                    )
                    OutlinedTextField(
                        value = pairingInput,
                        onValueChange = { pairingInput = it.filter { c -> c.isDigit() || c == ' ' || c == ':' || c == '.' } },
                        label = { Text("Code then port (in-app box, backup)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            val (code, port) = RoomProbe.parseCodeAndPort(pairingInput)
                            if (code == null) {
                                RoomProbeState.append("Pairing: type the 6-digit code then the port, together.")
                            } else {
                                CoroutineScope(Dispatchers.IO).launch {
                                    RoomProbe.pair(this@RoomProbeActivity, code, port)
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Pair with the code in this box") }
                    OutlinedTextField(
                        value = connectPort,
                        onValueChange = { connectPort = it.filter { c -> c.isDigit() } },
                        label = { Text("Connect port (only if probe asks for it)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            CoroutineScope(Dispatchers.IO).launch {
                                RoomProbe.runProbe(this@RoomProbeActivity, connectPort.toIntOrNull())
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "Working..." else "3. Run room probe") }
                    SelectionContainer {
                        Text(log, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
