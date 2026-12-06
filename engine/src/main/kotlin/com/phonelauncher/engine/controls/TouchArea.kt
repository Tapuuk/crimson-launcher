package com.phonelauncher.engine.controls

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Touch on the game itself, outside any control. In the world (mouse grabbed): drag turns the camera, a tap uses
 * or places, and holding still breaks; with [gestures] off only the camera turns. On a screen with a cursor: the
 * cursor follows the finger, a tap clicks, dragging past [slop] holds the left button (moving items), holding still
 * right-clicks, and a second finger scrolls. In [mouseMode] the finger moves the cursor like a touchpad instead:
 * a tap clicks where the cursor is, holding still then dragging moves items, and a two-finger tap right-clicks.
 * Times are in ms; the caller calls [tick] once [longPressMs] after a press.
 */
class TouchArea(
    private val sink: InputSink,
    private val slop: Float,
    private val scrollStep: Float,
    var longPressMs: Long = 300,
    var lookSpeed: Float = 1f,
) {
    private enum class State { IDLE, PENDING, LOOKING, BREAKING, DRAGGING, POINTING, DONE, SCROLLING }

    var gestures = true
    var mouseMode = false
    var mouseSpeed = 1f
    /** Vertical shift in view pixels added when mapping screen touches onto a keyboard-shifted surface. */
    var yOffset = 0f
    /** The cursor in mouse mode, in view pixels, kept inside [setBounds]. */
    var cursorX = 0f; private set
    var cursorY = 0f; private set
    private var boundsW = 0f
    private var boundsH = 0f

    private var state = State.IDLE
    private var grabbed = false
    private var pad = false
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var finger1Y = 0f
    private var downAt = 0L
    private var scrollAcc = 0f
    private var scrollY = 0f
    private var scrollMidY = 0f
    private var scrolled = false

    val active: Boolean get() = state != State.IDLE

    fun setBounds(w: Float, h: Float) {
        if (boundsW == 0f) { cursorX = w / 2; cursorY = h / 2 }
        boundsW = w; boundsH = h
        cursorX = cursorX.coerceIn(0f, w); cursorY = cursorY.coerceIn(0f, h)
    }

    fun down(x: Float, y: Float, now: Long) {
        grabbed = sink.grabbing
        pad = !grabbed && mouseMode
        startX = x; startY = y; lastX = x; lastY = y; finger1Y = y
        downAt = now
        state = State.PENDING
        if (pad) sink.cursorTo(cursorX, cursorY + yOffset) else if (!grabbed) sink.cursorTo(x, y + yOffset)
    }

    fun move(x: Float, y: Float, now: Long) {
        finger1Y = y
        when (state) {
            State.IDLE, State.SCROLLING, State.DONE -> return
            State.PENDING -> if (hypot(x - startX, y - startY) > slop) {
                state = when {
                    grabbed -> State.LOOKING
                    pad -> State.POINTING
                    else -> State.DRAGGING.also { sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, true) }
                }
            }
            else -> {}
        }
        if (state == State.PENDING) return
        when {
            grabbed -> sink.cursorBy((x - lastX) * lookSpeed, (y - lastY) * lookSpeed)
            pad -> {
                cursorX = (cursorX + (x - lastX) * mouseSpeed).coerceIn(0f, boundsW)
                cursorY = (cursorY + (y - lastY) * mouseSpeed).coerceIn(0f, boundsH)
                sink.cursorTo(cursorX, cursorY + yOffset)
            }
            else -> sink.cursorTo(x, y + yOffset)
        }
        lastX = x; lastY = y
    }

    /** Fires the long press when the finger has stayed put long enough. */
    fun tick(now: Long) {
        if (state != State.PENDING || now - downAt < longPressMs) return
        when {
            grabbed && !gestures -> state = State.LOOKING
            grabbed -> {
                state = State.BREAKING
                sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, true)
            }
            pad -> {
                state = State.DRAGGING
                sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, true)
            }
            else -> {
                state = State.DONE
                sink.mouse(ControlKeys.GLFW_MOUSE_RIGHT, true)
                sink.mouse(ControlKeys.GLFW_MOUSE_RIGHT, false)
            }
        }
    }

    fun up(now: Long) {
        tick(now)
        when (state) {
            State.PENDING -> if (!grabbed || gestures) {
                val button = if (grabbed) ControlKeys.GLFW_MOUSE_RIGHT else ControlKeys.GLFW_MOUSE_LEFT
                sink.mouse(button, true)
                sink.mouse(button, false)
            }
            State.BREAKING, State.DRAGGING -> sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, false)
            else -> {}
        }
        state = State.IDLE
    }

    /** The touch was taken away (pause, focus loss, a controller): release a held button, never click. */
    fun cancel() {
        if (state == State.BREAKING || state == State.DRAGGING) sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, false)
        state = State.IDLE
    }

    /** A second finger on a screen with a cursor: scroll by two-finger vertical movement instead of clicking. */
    fun secondDown(y: Float) {
        if (grabbed || state == State.IDLE) return
        if (state == State.DRAGGING) sink.mouse(ControlKeys.GLFW_MOUSE_LEFT, false)
        state = State.SCROLLING
        scrollY = y
        scrollMidY = (finger1Y + y) / 2f
        scrollAcc = 0f
        scrolled = false
    }

    fun secondMove(y: Float) {
        if (state != State.SCROLLING) return
        val delta = y - scrollY
        scrollY = y
        scrollMidY = (finger1Y + y) / 2f
        emitScroll(delta)
    }

    /** Two-finger touchpad scroll: follows the midpoint of both fingers moving together. */
    fun scrollMove(y1: Float, y2: Float) {
        if (state != State.SCROLLING) return
        val mid = (y1 + y2) / 2f
        val delta = mid - scrollMidY
        finger1Y = y1
        scrollY = y2
        scrollMidY = mid
        emitScroll(delta)
    }

    private fun emitScroll(delta: Float) {
        scrollAcc += delta
        while (abs(scrollAcc) >= scrollStep) {
            val dir = if (scrollAcc > 0) 1f else -1f
            sink.scroll(dir)
            scrolled = true
            scrollAcc -= dir * scrollStep
        }
    }

    /** In mouse mode a second finger lifted without scrolling is a right click. */
    fun secondUp() {
        if (state != State.SCROLLING) return
        if (!scrolled && pad) {
            sink.mouse(ControlKeys.GLFW_MOUSE_RIGHT, true)
            sink.mouse(ControlKeys.GLFW_MOUSE_RIGHT, false)
            scrolled = true
        }
        // Keep the remaining finger from clicking or dragging once the two-finger gesture ends.
        state = State.DONE
    }
}
