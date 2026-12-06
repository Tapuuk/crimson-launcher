package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.ViewParent
import android.view.Window
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * A controller's face and shoulder buttons, mapped for the launcher's pages: A clicks the focused control, B goes back,
 * L1 and R1 switch the page's tabs, and Start runs the page's main action. The D-pad and left stick already move focus
 * on their own.
 */
object GamepadKeys {
    /** True while a controller is the last thing used; touch or a real keyboard makes it false. */
    var padActive by mutableStateOf(false)
        private set

    /** True after a keyboard or controller key event until the next touch. */
    var navActive by mutableStateOf(false)
        private set

    /** The open controller keyboard, which takes every controller key sent to [captureOwner]'s window while it is up. */
    internal var capture: ((KeyEvent) -> Unit)? = null
        private set
    internal var captureOwner: Any? = null
        private set

    /** Keys whose press went to the controller keyboard; their release is swallowed even after the keyboard closed. */
    private val captured = HashSet<Long>()
    private val triggers = HashMap<Int, Triggers>()

    private class Triggers {
        var analogL = false
        var analogR = false
        var digitalL = false
        var digitalR = false
        var l = false
        var r = false
    }

    /** Gives every controller key sent to [owner]'s window to [sink] until [endCapture]. */
    internal fun startCapture(owner: Any?, sink: (KeyEvent) -> Unit) {
        capture = sink
        captureOwner = owner
    }

    internal fun endCapture(sink: (KeyEvent) -> Unit) {
        if (capture !== sink) return
        capture = null
        captureOwner = null
    }

    /**
     * Handles [event] when it is one of those buttons and returns true; returns null for every other key. Both halves of
     * a press are consumed, so the system's own fallback for an unhandled button (B as Back, X as Delete, Start as
     * Center) never runs as well. Start only acts in the app's main window ([main]), so it never plays behind a sheet or
     * menu. [window] is the root view of the window the event arrived in; null matches any window.
     */
    fun route(event: KeyEvent, dispatch: (KeyEvent) -> Boolean, back: () -> Unit, main: Boolean = false, window: Any? = null): Boolean? {
        val pad = fromController(event) || KeyEvent.isGamepadButton(event.keyCode)
        if (pad) {
            padActive = true
            navActive = true
        } else if (fromRealKeyboard(event)) {
            padActive = false
            navActive = true
        } else if (isNavigationKey(event)) {
            navActive = true
        }
        val id = keyId(event)
        if (event.action == KeyEvent.ACTION_UP && captured.remove(id)) {
            sinkFor(window)?.invoke(event)
            return true
        }
        if (pad && isTrigger(event.keyCode)) {
            val edge = digitalTrigger(event)
            val sink = sinkFor(window)
            if (sink != null) {
                if (edge) sink(event)
                return true
            }
        } else if (pad) {
            sinkFor(window)?.let {
                if (event.action == KeyEvent.ACTION_DOWN) captured += id
                it(event)
                return true
            }
        }
        return buttons(event, dispatch, back, main, pad, window)
    }

    /** Called when a window loses focus: the system has already cancelled the presses it was holding. */
    fun focusLost() {
        captured.clear()
        triggers.clear()
    }

    internal fun reset() {
        capture = null
        captureOwner = null
        captured.clear()
        triggers.clear()
        padActive = false
        navActive = false
    }

    /** A tap or click anywhere in the app. */
    fun touched() {
        padActive = false
        navActive = false
    }

    /**
     * The triggers are axes on most controllers; while the keyboard is up they become LT and RT presses for it. Pads
     * that also send the digital L2 and R2 keys give one press per pull, not two.
     */
    fun motion(event: MotionEvent, window: Any? = null) {
        if (event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK || event.actionMasked != MotionEvent.ACTION_MOVE) return
        val t = triggers.getOrPut(event.deviceId) { Triggers() }
        t.analogL = hysteresis(t.analogL, maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)))
        t.analogR = hysteresis(t.analogR, maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)))
        val sink = sinkFor(window)
        val l = t.analogL || t.digitalL
        if (l != t.l) {
            t.l = l
            sink?.invoke(triggerKey(event, KeyEvent.KEYCODE_BUTTON_L2, l))
        }
        val r = t.analogR || t.digitalR
        if (r != t.r) {
            t.r = r
            sink?.invoke(triggerKey(event, KeyEvent.KEYCODE_BUTTON_R2, r))
        }
    }

    private fun hysteresis(was: Boolean, value: Float) = if (was) value >= TRIGGER_UP else value > TRIGGER_DOWN

    /** Records a digital L2 or R2 key and returns true when it changes whether that trigger counts as held. */
    private fun digitalTrigger(event: KeyEvent): Boolean {
        val t = triggers.getOrPut(event.deviceId) { Triggers() }
        val down = event.action == KeyEvent.ACTION_DOWN
        return if (event.keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
            t.digitalL = down
            val held = t.digitalL || t.analogL
            (held != t.l).also { t.l = held }
        } else {
            t.digitalR = down
            val held = t.digitalR || t.analogR
            (held != t.r).also { t.r = held }
        }
    }

    private fun isTrigger(code: Int) = code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2

    private fun sinkFor(window: Any?): ((KeyEvent) -> Unit)? {
        val sink = capture ?: return null
        val owner = captureOwner
        return if (owner == null || window == null || owner === window) sink else null
    }

    private fun keyId(e: KeyEvent) = (e.deviceId.toLong() shl 32) or (e.keyCode.toLong() and 0xffffffffL)

    private fun triggerKey(e: MotionEvent, code: Int, down: Boolean) = KeyEvent(
        e.downTime, e.eventTime, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0, e.deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD,
    )

    private const val TRIGGER_DOWN = 0.5f
    private const val TRIGGER_UP = 0.3f

    private fun fromRealKeyboard(e: KeyEvent) = e.source and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD &&
        e.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && e.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 && !e.isSystem

    private fun isNavigationKey(e: KeyEvent) =
        e.keyCode != KeyEvent.KEYCODE_UNKNOWN && e.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 && !e.isSystem

    private fun buttons(event: KeyEvent, dispatch: (KeyEvent) -> Boolean, back: () -> Unit, main: Boolean, pad: Boolean, window: Any?): Boolean? =
        when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> {
                dispatch(event.withKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
                true
            }
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) back()
                true
            }
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    TabShortcuts.shift(if (event.keyCode == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1, window)
                }
                true
            }
            KeyEvent.KEYCODE_BUTTON_START -> if (main && StartShortcut.armed) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) StartShortcut.run()
                true
            } else {
                unhandled(event, dispatch, pad)
            }
            else -> unhandled(event, dispatch, pad)
        }

    /**
     * A controller button the launcher has no use for still reaches the window's views, but is consumed either way: an
     * unhandled one would come back from the system as its fallback key (X as Delete, Y as Space, Start, L3 and R3 as
     * Center, Select as Menu). Guide keeps the system's own handling.
     */
    private fun unhandled(event: KeyEvent, dispatch: (KeyEvent) -> Boolean, pad: Boolean): Boolean? {
        if (!pad || !KeyEvent.isGamepadButton(event.keyCode) || event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE) return null
        dispatch(event)
        return true
    }

    /** True for a key that came from a controller, the stick's synthesized D-pad presses included. */
    fun fromController(event: KeyEvent): Boolean {
        val s = event.source
        return s and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || s and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    }

    private fun KeyEvent.withKeyCode(code: Int) =
        KeyEvent(downTime, eventTime, action, code, repeatCount, metaState, deviceId, scanCode, flags, source)
}

/**
 * What L1 and R1 switch in one window: the most recently shown [PageTabs] there. A window without tabs switches its
 * [ConnectedChoice] instead: the one holding focus, or the only one on screen.
 */
internal object TabShortcuts {
    private class Tabs(val window: Any?, val shift: (Int) -> Unit)

    private val handlers = ArrayList<Tabs>()
    private val choices = ArrayList<ChoiceShortcut>()

    class ChoiceShortcut(val hasFocus: () -> Boolean, val shift: (Int) -> Unit, val window: Any? = null)

    fun register(window: Any? = null, handler: (Int) -> Unit): () -> Unit {
        val tabs = Tabs(window, handler)
        handlers += tabs
        return { handlers.remove(tabs) }
    }

    fun registerChoice(choice: ChoiceShortcut): () -> Unit {
        choices += choice
        return { choices.remove(choice) }
    }

    /** Switches the tabs or choice of [window], the root view the key arrived in; null looks at every window. */
    fun shift(by: Int, window: Any? = null) {
        fun mine(w: Any?) = window == null || w == null || w === window
        val tabs = handlers.lastOrNull { mine(it.window) }
        if (tabs != null) return tabs.shift(by)
        val here = choices.filter { mine(it.window) }
        (here.lastOrNull { it.hasFocus() } ?: here.singleOrNull())?.shift?.invoke(by)
    }
}

/** The page's main action that Start runs: the most recently shown [StartAction] wins. */
internal object StartShortcut {
    private val actions = ArrayList<() -> Unit>()

    val armed: Boolean get() = actions.isNotEmpty()

    fun register(action: () -> Unit): () -> Unit {
        actions += action
        return { actions.remove(action) }
    }

    fun run() {
        actions.lastOrNull()?.invoke()
    }
}

/**
 * Makes [action] the page's main action for the controller's Start button while this is shown and [enabled], and
 * while its [FocusScreen] is not animating away.
 */
@Composable
fun StartAction(enabled: Boolean, action: () -> Unit) {
    val current by rememberUpdatedState(action)
    val live = enabled && LocalFocusScreenActive.current
    DisposableEffect(live) {
        val unregister = if (live) StartShortcut.register { current() } else ({})
        onDispose { unregister() }
    }
}

/** A window's callback with the controller buttons mapped; Back goes to the window's own back handling. */
private class GamepadWindowCallback(
    private val base: Window.Callback,
    private val window: Window,
    private val main: Boolean,
) : Window.Callback by base {
    private val root: Any? get() = window.peekDecorView()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        GamepadKeys.route(event, base::dispatchKeyEvent, ::back, main, root) ?: base.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) GamepadKeys.touched()
        return base.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        GamepadKeys.motion(event, root)
        return base.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) GamepadKeys.focusLost()
        base.onWindowFocusChanged(hasFocus)
    }

    // Kotlin's delegation skips Java default methods, so these would otherwise drop the base callback's handling.
    override fun onPointerCaptureChanged(hasCapture: Boolean) = base.onPointerCaptureChanged(hasCapture)

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        base.onProvideKeyboardShortcuts(data, menu, deviceId)

    private fun back() {
        val owner = base as? OnBackPressedDispatcherOwner
        if (owner != null) {
            owner.onBackPressedDispatcher.onBackPressed()
        } else {
            base.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            base.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
    }
}

/** Maps the controller buttons in this window until the returned function is called; [main] for an activity's own window. */
internal fun Window.mapGamepadKeys(main: Boolean = false): () -> Unit {
    val base = callback ?: return {}
    if (base is GamepadWindowCallback) return {}
    val wrapped = GamepadWindowCallback(base, this, main)
    callback = wrapped
    return { if (callback === wrapped) callback = base }
}

/** Maps the controller buttons in the dialog window this is composed in: a sheet or a dialog. */
@Composable
internal fun GamepadDialogKeys() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = generateSequence(view.parent as ViewParent?) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        val unmap = window?.mapGamepadKeys() ?: {}
        onDispose { unmap() }
    }
}

/**
 * The controller buttons inside a popup menu, which has no dialog window to hook: A clicks the focused entry and B
 * closes the menu. It works once an entry has focus, which [GroupedMenu] gives the first one.
 */
@Composable
internal fun gamepadPopupKeys(onDismiss: () -> Unit): Modifier {
    val view = LocalView.current
    val dismiss by rememberUpdatedState(onDismiss)
    val inside = remember { booleanArrayOf(false) }
    // A key sent on to the popup's views comes back through this same handler; that pass goes to the views as is.
    val dispatch = { e: KeyEvent ->
        inside[0] = true
        try {
            view.dispatchKeyEvent(e)
        } finally {
            inside[0] = false
        }
    }
    return Modifier.onPreviewKeyEvent {
        if (inside[0]) false else GamepadKeys.route(it.nativeKeyEvent, dispatch, { dismiss() }, window = view.rootView) ?: false
    }
}
