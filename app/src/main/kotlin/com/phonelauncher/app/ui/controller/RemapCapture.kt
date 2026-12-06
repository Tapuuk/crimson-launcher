package com.phonelauncher.app.ui.controller

import android.view.KeyEvent
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Waits for the controller button to remap: [start] arms it, the next press of one of [buttons], or of any other
 * controller button but Guide, picks that button, and
 * after [timeoutMs] or [cancel] it stops waiting. Every half of that press is used up, so the button never also clicks
 * or goes back on the page that opens next.
 */
@Stable
class RemapCapture(private val buttons: Set<Int>, private val timeoutMs: Long = TIMEOUT_MS) {
    sealed interface Result {
        /** Not for the capture: the page handles it as usual. */
        data object Pass : Result

        /** Used up without picking anything. */
        data object Swallow : Result

        data class Picked(val button: Int) : Result
    }

    var waiting by mutableStateOf(false)
        private set
    private var deadline = 0L
    private val held = HashSet<Int>()

    fun start(nowMs: Long) {
        waiting = true
        deadline = nowMs + timeoutMs
    }

    fun cancel() {
        waiting = false
    }

    fun remainingMs(nowMs: Long): Long = if (waiting) (deadline - nowMs).coerceAtLeast(0) else 0

    /** Stops waiting once the time is up; true if it did. */
    fun expire(nowMs: Long): Boolean {
        if (!waiting || nowMs < deadline) return false
        waiting = false
        return true
    }

    /** One key event: [fromPad] for a controller's own buttons, so a keyboard keeps working while this waits. */
    fun key(code: Int, down: Boolean, repeat: Int, fromPad: Boolean, nowMs: Long): Result {
        if (!down) return if (held.remove(code)) Result.Swallow else Result.Pass
        expire(nowMs)
        if (code in held) return Result.Swallow
        if (!waiting || !fromPad) return Result.Pass
        held += code
        if (repeat > 0 || !(code in buttons || isExtraButton(code))) return Result.Swallow
        waiting = false
        return Result.Picked(code)
    }

    companion object {
        const val TIMEOUT_MS = 5_000L

        /** A controller button past the usual ones, like C, Z or BUTTON_1 to 16. Guide stays out: it opens the menu. */
        fun isExtraButton(code: Int): Boolean =
            code in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_SELECT ||
                code in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ||
                code == KeyEvent.KEYCODE_MEDIA_RECORD
    }
}
