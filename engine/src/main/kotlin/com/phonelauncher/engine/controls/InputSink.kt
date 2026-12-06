package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode
import org.lwjgl.glfw.CallbackBridge

/** Where touch, mouse and gamepad input goes. Positions are in view pixels; the game window may be scaled. */
interface InputSink {
    /** True while the game holds the mouse (in the world); false while a screen with a cursor is open. */
    val grabbing: Boolean
    fun key(glfw: Int, down: Boolean)
    fun mouse(button: Int, down: Boolean)
    fun cursorTo(x: Float, y: Float)
    fun cursorBy(dx: Float, dy: Float)
    fun scroll(amount: Float)
    fun char(c: Char)
}

/** Sends input to the game through CallbackBridge, which also feeds SDL when the game uses it. */
object BridgeInput : InputSink {
    override val grabbing: Boolean get() = CallbackBridge.isGrabbing()

    override fun key(glfw: Int, down: Boolean) {
        CallbackBridge.setModifiers(glfw, down)
        CallbackBridge.sendKeycode(glfw, '\u0000', 0, CallbackBridge.getCurrentMods(), down)
    }

    override fun mouse(button: Int, down: Boolean) = CallbackBridge.sendMouseButton(button, down)

    override fun cursorTo(x: Float, y: Float) {
        val s = CallbackBridge.scaleFactor
        CallbackBridge.sendCursorPos(x * s, y * s)
    }

    override fun cursorBy(dx: Float, dy: Float) {
        val s = CallbackBridge.scaleFactor
        var x = CallbackBridge.mouseX + dx * s
        var y = CallbackBridge.mouseY + dy * s
        if (!grabbing) {
            x = clampCursor(x, CallbackBridge.windowWidth)
            y = clampCursor(y, CallbackBridge.windowHeight)
        }
        CallbackBridge.sendCursorPos(x, y)
    }

    /** Keeps a menu cursor inside a window [size] pixels wide; an unknown size leaves it as it is. */
    fun clampCursor(v: Float, size: Int): Float = if (size <= 0) v else v.coerceIn(0f, (size - 1).toFloat())

    override fun scroll(amount: Float) = CallbackBridge.sendScroll(0f, amount)

    override fun char(c: Char) {
        when (c) {
            '\n' -> tap(LwjglGlfwKeycode.GLFW_KEY_ENTER.toInt())
            '\b' -> tap(LwjglGlfwKeycode.GLFW_KEY_BACKSPACE.toInt())
            else -> CallbackBridge.sendChar(c, CallbackBridge.getCurrentMods())
        }
    }

    private fun tap(key: Int) {
        key(key, true)
        key(key, false)
    }
}
