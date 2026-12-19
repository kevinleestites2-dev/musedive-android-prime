// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import kotlinx.coroutines.flow.MutableStateFlow

/** Shared probe log/status so the notification pairing flow and the screen agree. */
object RoomProbeState {
    val log = MutableStateFlow("Muse's room probe ready.\n")
    val busy = MutableStateFlow(false)

    fun append(line: String) {
        log.value = log.value + line + "\n"
    }

    fun clear() {
        log.value = ""
    }
}
