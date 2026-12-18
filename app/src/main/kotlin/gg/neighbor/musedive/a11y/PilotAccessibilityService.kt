// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger

/**
 * MuseDive's hands and eyes on Android. It time-stamps events for the settle wait; reading and acting
 * happen in [AccessibilityPhone] when a Muse command asks for it.
 */
class PilotAccessibilityService : AccessibilityService() {
    val cursor = MuseCursor(this)
    private var companionFace: MuseCompanion? = null
    @Volatile var lastEventMs: Long = 0
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        companionFace?.stop()
        companionFace = MuseCompanion(this).also { it.start() }
        lastEventMs = SystemClock.uptimeMillis()
        // Accessibility services are started by the system after a reboot and may start the link from the background.
        val prefs = museDive.prefs
        if (prefs.agreed.value && prefs.shouldRun && !MuseLinkService.running.value && !MuseLinkService.start(this, withMicrophone = false)) {
            // Android refused the background start: an accessibility service may open an activity, and the
            // invisible TalkActivity starts the link from the foreground.
            runCatching {
                startActivity(TalkTrigger.intent(this).putExtra(TalkActivity.EXTRA_START_ONLY, true))
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventMs = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = cursor.clear()

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        companionFace?.stop()
        companionFace = null
        cursor.clear()
        if (current === this) current = null
    }

    companion object {
        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}
