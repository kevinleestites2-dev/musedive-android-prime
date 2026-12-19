// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Floating pairing-code box that sits OVER the Settings pairing dialog.
 * The notification-drawer reply box does not act right on Kevin's phone,
 * and leaving the dialog to type inside the app kills the pairing code —
 * so the box comes to the dialog instead. No drawer, no switching apps.
 */
object PairingOverlay {

    private var view: LinearLayout? = null

    fun canShow(context: Context): Boolean =
        Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

    fun show(context: Context) {
        val app = context.applicationContext
        hide(app)
        val windowManager = app.getSystemService(WindowManager::class.java) ?: return

        val layout = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1C1C1E"))
            setPadding(48, 36, 48, 36)
        }
        val label = TextView(app).apply {
            text = "Muse's room pairing\nType the code, then the port under it, together, no space."
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val input = EditText(app).apply {
            hint = "Code then port"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 22f
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        val pairButton = Button(app).apply { text = "Pair" }
        val closeButton = Button(app).apply { text = "Close this box" }
        layout.addView(label)
        layout.addView(input)
        layout.addView(pairButton)
        layout.addView(closeButton)

        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        pairButton.setOnClickListener {
            val typed = input.text.toString().trim()
            val (code, port) = RoomProbe.parseCodeAndPort(typed)
            hide(app)
            if (code == null) {
                RoomProbeState.append(
                    "Pairing: could not read a 6-digit code from \"$typed\". " +
                        "Tap Pair Muse's room and type the code then the port, together.",
                )
                return@setOnClickListener
            }
            CoroutineScope(Dispatchers.IO).launch { RoomProbe.pair(app, code, port) }
        }
        closeButton.setOnClickListener { hide(app) }

        runCatching { windowManager.addView(layout, params) }
            .onSuccess {
                view = layout
                input.requestFocus()
                val imm = app.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                RoomProbeState.append(
                    "Code box is floating at the bottom of your screen. Open " +
                        "\"Pair device with pairing code\" and type into the box — no drawer.",
                )
            }
            .onFailure {
                RoomProbeState.append("Pairing: the floating code box could not open: ${it.message}")
            }
    }

    fun hide(context: Context) {
        val current = view ?: return
        view = null
        val windowManager = context.applicationContext
            .getSystemService(WindowManager::class.java) ?: return
        runCatching { windowManager.removeView(current) }
    }
}
