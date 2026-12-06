package com.phonelauncher.engine.controls

import android.view.InputDevice
import android.view.KeyEvent

/**
 * A mouse's back side button is the game's mouse button 4. Android also turns it into a Back key, which must not
 * close menus or send Esc. With predictive back that key reaches only the back callback, so the button's own
 * press or release, seen moments earlier, marks it there.
 */
object MouseBack {
    const val WINDOW_MS = 300L

    fun isMouseKey(e: KeyEvent): Boolean = e.keyCode == KeyEvent.KEYCODE_BACK &&
        (e.isFromSource(InputDevice.SOURCE_MOUSE) || e.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE))

    fun justUsed(changedAt: Long, now: Long): Boolean = changedAt != 0L && now - changedAt in 0..WINDOW_MS
}
