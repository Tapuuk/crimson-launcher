package com.phonelauncher.engine.controls

import android.view.KeyEvent

/**
 * Finds the press that toggles the controller panel: the Guide button, or Select and Start pressed together on the
 * same controller. The chord works on every controller, since some phones keep the Guide button for themselves.
 * Select or Start alone waits up to [WINDOW_MS] for its partner before it goes on to the game; when the partner comes
 * in time, neither press nor its release reaches the game. Any other button from that controller lets a waiting press
 * go first, so the game sees the buttons in the order they were pressed.
 */
class PanelChord {
    sealed interface Out {
        data object Toggle : Out
        data class Key(val keyCode: Int, val down: Boolean, val device: Int = 0) : Out
    }

    private class Pad {
        var pending: Int? = null
        var pendingAt = 0L
        var pendingReleased = false
        /** Buttons whose releases belong to a toggle and are dropped. */
        val swallowed = HashSet<Int>()
    }

    private val pads = HashMap<Int, Pad>()

    /** When the caller should call [tick] next, or null when nothing waits. */
    val deadline: Long? get() = pads.values.mapNotNull { p -> p.pending?.let { p.pendingAt + WINDOW_MS } }.minOrNull()

    /**
     * One button event from controller [device]. Returns what to do, in order: the toggle and the key events that go
     * on to the game. A key this class does not handle is passed through after anything that waited.
     */
    fun key(keyCode: Int, down: Boolean, now: Long, device: Int = 0): List<Out> {
        val out = ArrayList<Out>(2)
        tick(now, out)
        if (keyCode == KeyEvent.KEYCODE_BUTTON_MODE) {
            if (down) out += Out.Toggle
            return out
        }
        val pad = pads.getOrPut(device, ::Pad)
        if (!down && pad.swallowed.remove(keyCode)) return out
        if (keyCode != KeyEvent.KEYCODE_BUTTON_SELECT && keyCode != KeyEvent.KEYCODE_BUTTON_START) {
            flush(pad, device, out)
            out += Out.Key(keyCode, down, device)
            return out
        }
        val waiting = pad.pending
        if (down) {
            when (waiting) {
                null -> wait(pad, keyCode, now)
                keyCode -> if (pad.pendingReleased) {
                    flush(pad, device, out)
                    wait(pad, keyCode, now)
                }
                else -> {
                    pad.pending = null
                    if (!pad.pendingReleased) pad.swallowed += waiting
                    pad.swallowed += keyCode
                    out += Out.Toggle
                }
            }
        } else if (waiting == keyCode) {
            pad.pendingReleased = true
        } else {
            out += Out.Key(keyCode, false, device)
        }
        return out
    }

    /** Lets a press that waited too long for its partner go on to the game. */
    fun tick(now: Long): List<Out> = ArrayList<Out>(2).also { tick(now, it) }

    /** Lets [device]'s waiting press go on to the game now, as another of its buttons is about to. */
    fun flush(device: Int): List<Out> = ArrayList<Out>(2).also { out -> pads[device]?.let { flush(it, device, out) } }

    private fun wait(pad: Pad, keyCode: Int, now: Long) {
        pad.pending = keyCode
        pad.pendingAt = now
        pad.pendingReleased = false
    }

    private fun tick(now: Long, out: MutableList<Out>) {
        for ((device, pad) in pads) if (pad.pending != null && now - pad.pendingAt >= WINDOW_MS) flush(pad, device, out)
    }

    private fun flush(pad: Pad, device: Int, out: MutableList<Out>) {
        val waiting = pad.pending ?: return
        pad.pending = null
        out += Out.Key(waiting, true, device)
        if (pad.pendingReleased) out += Out.Key(waiting, false, device)
    }

    /** Forgets a controller that went away; its waiting press is dropped. */
    fun forget(device: Int) {
        pads.remove(device)
    }

    fun reset() {
        pads.clear()
    }

    companion object {
        const val WINDOW_MS = 150L
    }
}
