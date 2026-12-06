package com.phonelauncher.engine.controls

import android.view.KeyEvent
import java.nio.ByteBuffer
import java.nio.FloatBuffer

/**
 * Controller passthrough for controller mods (Controlify, MidnightControls): the controller's state goes into the
 * GLFW gamepad buffers libpojavexec shares with the game, which reads them as an Xbox 360 pad. Used once the game
 * asks for a joystick; vanilla never does. Triggers are 0 to 1, as in Amethyst, which these mods are tested with.
 */
class DirectPad(private val buttons: ByteBuffer, private val axes: FloatBuffer) {
    /** A button press or release. Returns false for keys that are not controller buttons. */
    fun button(keyCode: Int, down: Boolean): Boolean {
        val state = if (down) PRESS else RELEASE
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_L2 -> axes.put(AXIS_LT, if (down) 1f else 0f)
            KeyEvent.KEYCODE_BUTTON_R2 -> axes.put(AXIS_RT, if (down) 1f else 0f)
            else -> buttons.put(glfwButton(keyCode) ?: return false, state)
        }
        return true
    }

    fun axes(lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float, hatX: Float, hatY: Float) {
        axes.put(AXIS_LX, lx).put(AXIS_LY, ly).put(AXIS_RX, rx).put(AXIS_RY, ry).put(AXIS_LT, lt).put(AXIS_RT, rt)
        buttons.put(DPAD_LEFT, if (hatX < -0.85f) PRESS else RELEASE)
        buttons.put(DPAD_RIGHT, if (hatX > 0.85f) PRESS else RELEASE)
        buttons.put(DPAD_UP, if (hatY < -0.85f) PRESS else RELEASE)
        buttons.put(DPAD_DOWN, if (hatY > 0.85f) PRESS else RELEASE)
    }

    fun release() {
        for (i in 0 until BUTTONS) buttons.put(i, RELEASE)
        for (i in 0 until AXES) axes.put(i, 0f)
    }

    companion object {
        private const val PRESS: Byte = 1
        private const val RELEASE: Byte = 0
        private const val BUTTONS = 15
        private const val AXES = 6
        const val AXIS_LX = 0
        const val AXIS_LY = 1
        const val AXIS_RX = 2
        const val AXIS_RY = 3
        const val AXIS_LT = 4
        const val AXIS_RT = 5
        const val DPAD_UP = 11
        const val DPAD_RIGHT = 12
        const val DPAD_DOWN = 13
        const val DPAD_LEFT = 14

        /** GLFW_GAMEPAD_BUTTON_* for an Android controller key. */
        fun glfwButton(keyCode: Int): Int? = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> 0
            KeyEvent.KEYCODE_BUTTON_B -> 1
            KeyEvent.KEYCODE_BUTTON_X -> 2
            KeyEvent.KEYCODE_BUTTON_Y -> 3
            KeyEvent.KEYCODE_BUTTON_L1 -> 4
            KeyEvent.KEYCODE_BUTTON_R1 -> 5
            KeyEvent.KEYCODE_BUTTON_SELECT -> 6
            KeyEvent.KEYCODE_BUTTON_START -> 7
            KeyEvent.KEYCODE_BUTTON_MODE -> 8
            KeyEvent.KEYCODE_BUTTON_THUMBL -> 9
            KeyEvent.KEYCODE_BUTTON_THUMBR -> 10
            KeyEvent.KEYCODE_DPAD_UP -> DPAD_UP
            KeyEvent.KEYCODE_DPAD_RIGHT -> DPAD_RIGHT
            KeyEvent.KEYCODE_DPAD_DOWN -> DPAD_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> DPAD_LEFT
            else -> null
        }
    }
}
