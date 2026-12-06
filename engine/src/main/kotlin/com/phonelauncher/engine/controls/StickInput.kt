package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K

/**
 * The keys one joystick holds. It only walks; sprinting is the sprint button's. With forward lock on, letting go
 * pushed past the top edge keeps walking forward until a finger lands on the joystick again.
 */
class StickInput(private val sink: InputSink) {
    private val held = HashSet<Int>()

    /** The finger is past the top edge of a joystick that locks, so letting go now locks. */
    var armed = false
        private set
    /** Walking forward with no finger on the joystick. */
    var locked = false
        private set

    /** A finger lands on the joystick, which ends a forward lock. */
    fun down() {
        if (locked) clear()
    }

    /** The finger at ([nx], [ny]), in joystick radii from the centre. */
    fun move(nx: Float, ny: Float, forwardLock: Boolean) {
        val want = Joystick.keys(nx, ny)
        for (k in held - want) sink.key(k, false)
        for (k in want - held) sink.key(k, true)
        held.clear()
        held += want
        armed = forwardLock && Joystick.pastEdge(nx, ny)
    }

    /** The finger lifts; [cancel] lets go of everything even when armed. */
    fun up(cancel: Boolean = false) {
        if (!armed || cancel) {
            clear()
            return
        }
        for (k in held - FORWARD) sink.key(k, false)
        held.retainAll { it == FORWARD }
        if (held.add(FORWARD)) sink.key(FORWARD, true)
        armed = false
        locked = true
    }

    fun clear() {
        for (k in held) sink.key(k, false)
        held.clear()
        armed = false
        locked = false
    }

    private companion object {
        val FORWARD = K.GLFW_KEY_W.toInt()
    }
}
