package com.phonelauncher.app.ui.controller

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Which axes a controller uses for its right stick and its triggers, worked out from the axis ranges it reports. */
data class PadAxes(val rightX: Int, val rightY: Int, val leftTrigger: List<Range>, val rightTrigger: List<Range>) {
    data class Range(val axis: Int, val min: Float, val max: Float) {
        /** The axis value as 0 (released) to 1 (fully pulled), so a trigger resting at -1 reads 0. */
        fun scale(value: Float): Float =
            (if (max > min) (value - min) / (max - min) else value).coerceIn(0f, 1f)
    }

    companion object {
        private val LEFT = listOf(Range(MotionEvent.AXIS_LTRIGGER, 0f, 1f), Range(MotionEvent.AXIS_BRAKE, 0f, 1f))
        private val RIGHT = listOf(Range(MotionEvent.AXIS_RTRIGGER, 0f, 1f), Range(MotionEvent.AXIS_GAS, 0f, 1f))

        val DEFAULT = PadAxes(MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ, LEFT, RIGHT)

        /** [range] gives an axis's min and max, or null when the controller lacks it. */
        fun resolve(range: (Int) -> Pair<Float, Float>?): PadAxes {
            fun of(axis: Int) = range(axis)?.let { (min, max) -> Range(axis, min, max) }
            val left = listOfNotNull(of(MotionEvent.AXIS_LTRIGGER), of(MotionEvent.AXIS_BRAKE))
            val right = listOfNotNull(of(MotionEvent.AXIS_RTRIGGER), of(MotionEvent.AXIS_GAS))
            val z = of(MotionEvent.AXIS_Z)?.let { a -> of(MotionEvent.AXIS_RZ)?.let { a to it } }
            val r = of(MotionEvent.AXIS_RX)?.let { a -> of(MotionEvent.AXIS_RY)?.let { a to it } }
            val stickZ = r == null || (z != null && (left.isNotEmpty() || right.isNotEmpty()))
            val spare = if (stickZ) r else z
            return PadAxes(
                rightX = if (stickZ) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX,
                rightY = if (stickZ) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY,
                leftTrigger = left.ifEmpty { spare?.let { listOf(it.first) } ?: LEFT },
                rightTrigger = right.ifEmpty { spare?.let { listOf(it.second) } ?: RIGHT },
            )
        }

        fun of(device: InputDevice?): PadAxes =
            device?.let { d -> resolve { axis -> d.getMotionRange(axis)?.let { it.min to it.max } } } ?: DEFAULT
    }
}

/** What the controllers are doing right now, for the live test. */
@Stable
class PadLive {
    var pressed by mutableStateOf<List<Int>>(emptyList())
        private set
    var leftX by mutableStateOf(0f); private set
    var leftY by mutableStateOf(0f); private set
    var rightX by mutableStateOf(0f); private set
    var rightY by mutableStateOf(0f); private set
    var leftTrigger by mutableStateOf(0f); private set
    var rightTrigger by mutableStateOf(0f); private set

    /** Sees each key before the page does and uses it up by returning true, for waiting on a button to remap. */
    var intercept: ((KeyEvent) -> Boolean)? = null

    private class Pad {
        /** Each held button and which of [KEY], [ANALOG] and [HAT] hold it. */
        val held = HashMap<Int, Int>()
        /** Held buttons whose press [intercept] used up. */
        val used = HashSet<Int>()
        var hatX = 0
        var hatY = 0
        var leftDown = false
        var rightDown = false
    }

    private val pads = HashMap<Int, Pad>()
    private val axes = HashMap<Int, PadAxes>()
    /** (device, axis) pairs of triggers resting below 0 that have reported a value other than 0. */
    private val moved = HashSet<Long>()

    private fun pad(device: Int) = pads.getOrPut(device) { Pad() }

    /** Sets one source's press of [code] on [device]; returns the merged press or release, or null if neither. */
    internal fun button(device: Int, code: Int, source: Int, down: Boolean): Boolean? {
        val p = pad(device)
        val before = p.held[code] ?: 0
        val after = if (down) before or source else before and source.inv()
        if (after == 0) p.held.remove(code) else p.held[code] = after
        if ((before == 0) == (after == 0)) return null
        if (after != 0) {
            if (code !in pressed) pressed = pressed + code
        } else {
            p.used.remove(code)
            if (pads.values.none { code in it.held }) pressed = pressed - code
        }
        return after != 0
    }

    internal fun markUsed(device: Int, code: Int, used: Boolean) {
        val p = pad(device)
        if (used) p.used += code else p.used -= code
    }

    internal fun used(device: Int, code: Int): Boolean = pads[device]?.used?.contains(code) == true

    /** The L2 and R2 presses and releases the trigger values just crossed on [device], before merging with keys. */
    internal fun analog(device: Int, lt: Float, rt: Float): List<Pair<Int, Boolean>> = buildList {
        val p = pad(device)
        val l = if (p.leftDown) lt >= RELEASE else lt > PRESS
        val r = if (p.rightDown) rt >= RELEASE else rt > PRESS
        if (l != p.leftDown) { p.leftDown = l; add(KeyEvent.KEYCODE_BUTTON_L2 to l) }
        if (r != p.rightDown) { p.rightDown = r; add(KeyEvent.KEYCODE_BUTTON_R2 to r) }
    }

    /** The D-pad presses and releases the hat axes just crossed on [device], before merging with keys. */
    internal fun hat(device: Int, x: Float, y: Float): List<Pair<Int, Boolean>> = buildList {
        val p = pad(device)
        val nx = direction(x)
        val ny = direction(y)
        if (nx != p.hatX) {
            if (p.hatX != 0) add(hatKey(p.hatX, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT) to false)
            if (nx != 0) add(hatKey(nx, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT) to true)
            p.hatX = nx
        }
        if (ny != p.hatY) {
            if (p.hatY != 0) add(hatKey(p.hatY, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN) to false)
            if (ny != 0) add(hatKey(ny, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN) to true)
            p.hatY = ny
        }
    }

    /** The merged L2 and R2 presses and releases the trigger values just made on [device]. */
    fun triggers(lt: Float, rt: Float, device: Int = 0): List<Pair<Int, Boolean>> =
        analog(device, lt, rt).mapNotNull { (code, down) -> button(device, code, ANALOG, down)?.let { code to it } }

    fun motion(e: MotionEvent) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.actionMasked != MotionEvent.ACTION_MOVE) return
        val a = axes.getOrPut(e.deviceId) { PadAxes.of(e.device) }
        leftX = e.getAxisValue(MotionEvent.AXIS_X)
        leftY = e.getAxisValue(MotionEvent.AXIS_Y)
        rightX = e.getAxisValue(a.rightX)
        rightY = e.getAxisValue(a.rightY)
        leftTrigger = a.leftTrigger.maxOf { trigger(e.deviceId, it, e.getAxisValue(it.axis)) }
        rightTrigger = a.rightTrigger.maxOf { trigger(e.deviceId, it, e.getAxisValue(it.axis)) }
    }

    /**
     * [range]'s value on [device] as 0..1. Android reads an axis as 0 until the controller first sends it, which is half
     * pulled on a -1..1 trigger, so such a trigger reads 0 until it reports anything other than 0.
     */
    internal fun trigger(device: Int, range: PadAxes.Range, value: Float): Float {
        if (range.min < 0f) {
            val key = device.toLong() shl 32 or (range.axis.toLong() and 0xffffffffL)
            if (value != 0f) moved += key else if (key !in moved) return 0f
        }
        return range.scale(value)
    }

    /** Forgets every held button, stick, trigger and controller, for when input stops reaching this window. */
    fun clear() {
        pressed = emptyList()
        leftX = 0f; leftY = 0f; rightX = 0f; rightY = 0f
        leftTrigger = 0f; rightTrigger = 0f
        pads.clear()
        axes.clear()
        moved.clear()
    }

    internal companion object {
        const val KEY = 1
        const val ANALOG = 2
        const val HAT = 4
        const val PRESS = 0.5f
        const val RELEASE = 0.3f

        private fun direction(v: Float) = when {
            v > 0.5f -> 1
            v < -0.5f -> -1
            else -> 0
        }

        private fun hatKey(dir: Int, negative: Int, positive: Int) = if (dir < 0) negative else positive

        private fun has(source: Int, flag: Int) = source and flag == flag

        fun fromPad(source: Int, code: Int) =
            has(source, InputDevice.SOURCE_GAMEPAD) || has(source, InputDevice.SOURCE_JOYSTICK) ||
                code in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
                code in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16

        /**
         * A D-pad key Android made up from a stick or hat the page left unused, not a D-pad press. The hat's presses
         * come from [hat] instead, so these would only count stick drift as D-pad.
         */
        fun isMadeUpDpad(code: Int, source: Int, scanCode: Int, flags: Int): Boolean {
            if (code !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return false
            if (flags and KeyEvent.FLAG_FALLBACK != 0) return true
            return has(source, InputDevice.SOURCE_JOYSTICK) && !has(source, InputDevice.SOURCE_DPAD) && scanCode == 0
        }
    }
}

/**
 * Watches the window's controller input while on screen, without using it up. Compose has no joystick events and its
 * key events only reach the focused item, so this listens where the window hands events to the Activity.
 */
@Composable
fun rememberPadLive(): PadLive {
    val live = remember { PadLive() }
    val context = LocalContext.current
    val window = context.findActivity()?.window
    DisposableEffect(window) {
        val watcher = window?.callback?.let { Watcher(it, live) }
        if (watcher != null) window.callback = watcher
        onDispose { if (watcher != null) unlink(window, watcher) }
    }
    DisposableEffect(context) {
        val input = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = Unit
            override fun onInputDeviceRemoved(deviceId: Int) = live.clear()
            override fun onInputDeviceChanged(deviceId: Int) = live.clear()
        }
        input?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { input?.unregisterInputDeviceListener(listener) }
    }
    return live
}

private fun unlink(window: Window, watcher: Watcher) {
    val top = window.callback
    val next = unlink(top, watcher)
    if (next !== top) window.callback = next
}

/**
 * Takes [watcher] out of the callback chain that starts at [top] and returns the new top. Another screen's watcher may
 * sit above it; one that cannot be reached is left in place but only passes events on.
 */
internal fun unlink(top: Window.Callback?, watcher: Watcher): Window.Callback? {
    watcher.detached = true
    if (top === watcher) return watcher.inner
    var cur = top
    while (cur is Watcher) {
        if (cur.inner === watcher) {
            cur.inner = watcher.inner
            break
        }
        cur = cur.inner
    }
    return top
}

internal class Watcher(var inner: Window.Callback, private val live: PadLive) : Window.Callback {
    var detached = false

    private fun offer(e: KeyEvent) = live.intercept?.invoke(e) == true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (detached || PadLive.isMadeUpDpad(event.keyCode, event.source, event.scanCode, event.flags)) {
            return inner.dispatchKeyEvent(event)
        }
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> null
        }
        if (down == null || !PadLive.fromPad(event.source, event.keyCode)) return offer(event) || inner.dispatchKeyEvent(event)
        val device = event.deviceId
        val code = event.keyCode
        val change = live.button(device, code, PadLive.KEY, down)
        val used = if (change != null || event.repeatCount > 0) {
            offer(event).also { if (change == true) live.markUsed(device, code, it) }
        } else {
            live.used(device, code)
        }
        return used || inner.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (detached || !event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) {
            return inner.dispatchGenericMotionEvent(event)
        }
        live.motion(event)
        val device = event.deviceId
        val crossings = live.analog(device, live.leftTrigger, live.rightTrigger).map { it to PadLive.ANALOG } +
            live.hat(device, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
                .map { it to PadLive.HAT }
        var used = false
        for ((crossing, source) in crossings) {
            val (code, down) = crossing
            val change = live.button(device, code, source, down)
            val took = if (change == null) {
                live.used(device, code)
            } else {
                val key = KeyEvent(
                    event.downTime, event.eventTime, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                    code, 0, 0, device, 0, 0, event.source,
                )
                offer(key).also { if (change) live.markUsed(device, code, it) }
            }
            if (took) used = true
        }
        return used || inner.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus && !detached) live.clear()
        inner.onWindowFocusChanged(hasFocus)
    }

    override fun dispatchKeyShortcutEvent(event: KeyEvent?) = inner.dispatchKeyShortcutEvent(event)
    override fun dispatchTouchEvent(event: MotionEvent?) = inner.dispatchTouchEvent(event)
    override fun dispatchTrackballEvent(event: MotionEvent?) = inner.dispatchTrackballEvent(event)
    override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent?) = inner.dispatchPopulateAccessibilityEvent(event)
    override fun onCreatePanelView(featureId: Int): View? = inner.onCreatePanelView(featureId)
    override fun onCreatePanelMenu(featureId: Int, menu: Menu) = inner.onCreatePanelMenu(featureId, menu)
    override fun onPreparePanel(featureId: Int, view: View?, menu: Menu) = inner.onPreparePanel(featureId, view, menu)
    override fun onMenuOpened(featureId: Int, menu: Menu) = inner.onMenuOpened(featureId, menu)
    override fun onMenuItemSelected(featureId: Int, item: MenuItem) = inner.onMenuItemSelected(featureId, item)
    override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams?) = inner.onWindowAttributesChanged(attrs)
    override fun onContentChanged() = inner.onContentChanged()
    override fun onAttachedToWindow() = inner.onAttachedToWindow()
    override fun onDetachedFromWindow() = inner.onDetachedFromWindow()
    override fun onPanelClosed(featureId: Int, menu: Menu) = inner.onPanelClosed(featureId, menu)
    override fun onSearchRequested() = inner.onSearchRequested()
    override fun onSearchRequested(searchEvent: SearchEvent?) = inner.onSearchRequested(searchEvent)
    override fun onWindowStartingActionMode(callback: ActionMode.Callback?): ActionMode? =
        inner.onWindowStartingActionMode(callback)
    override fun onWindowStartingActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        inner.onWindowStartingActionMode(callback, type)
    override fun onActionModeStarted(mode: ActionMode?) = inner.onActionModeStarted(mode)
    override fun onActionModeFinished(mode: ActionMode?) = inner.onActionModeFinished(mode)
    override fun onPointerCaptureChanged(hasCapture: Boolean) = inner.onPointerCaptureChanged(hasCapture)
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        inner.onProvideKeyboardShortcuts(data, menu, deviceId)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
