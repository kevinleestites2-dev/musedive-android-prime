// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receives the 6-digit wireless-debugging pairing code typed into Prime's
 * notification reply, while the Settings pairing dialog stays open.
 * Accepts "123456" or "port 123456" if mDNS could not find the pairing port.
 */
class PairingCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reply = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(RoomProbe.KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
        context.getSystemService(NotificationManager::class.java)?.cancel(RoomProbe.NOTIFICATION_ID)
        if (reply.isEmpty()) {
            RoomProbeState.append("Pairing: no code received. Tap Pair Muse's room and try again.")
            return
        }
        val numbers = Regex("\\d+").findAll(reply).map { it.value }.toList()
        // Kevin typed code+port run together ("9364926469"): first 6 = code, rest = port.
        val joined = numbers.firstOrNull { it.length in 10..11 }
        val code = numbers.lastOrNull { it.length == 6 } ?: joined?.take(6)
        val port = numbers.firstOrNull { it.length in 4..5 }?.toIntOrNull()
            ?: joined?.drop(6)?.toIntOrNull()
        if (code == null) {
            RoomProbeState.append("Pairing: could not read a 6-digit code from \"$reply\".")
            return
        }
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            RoomProbe.pair(appContext, code, port)
        }
    }
}
