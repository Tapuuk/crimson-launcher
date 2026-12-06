package com.phonelauncher.engine.controls

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.text.InputType
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.util.SizeF
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.phonelauncher.engine.game.ControllerPanel
import com.phonelauncher.engine.game.PadTextKeyboard
import com.phonelauncher.engine.game.GameOverlay
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.phonelauncher.engine.R
import com.phonelauncher.engine.game.GameActivity
import net.kdt.pojavlaunch.GrabListener
import net.kdt.pojavlaunch.LwjglGlfwKeycode
import org.lwjgl.glfw.CallbackBridge
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the controls menu needs from the game window. */
interface GameWindow {
    val logFile: File?
    /** Game resolution as a fraction of the screen's. */
    val resolution: Float
    fun setResolution(scale: Float)
    fun quit()
}

/**
 * The controls layer of the game window: on-screen controls, their editor, the soft keyboard for chat, and
 * physical mouse and controller input. Layouts live in the app's files; each instance picks the one it starts with.
 */
@SuppressLint("ViewConstructor")
class GameControls(
    private val activity: Activity,
    private val gameDir: File?,
    windowScale: Float,
    private val window: GameWindow? = null,
    private val sink: InputSink = BridgeInput,
    /** The saved layout the instance starts with; null, or one no longer saved, starts with the default layout. */
    startLayout: String? = null,
    /** The instance being played, for its own controller settings and the controller panel. */
    private val instanceId: String? = null,
) : FrameLayout(activity), SensorEventListener {
    private val layouts = ControlLayoutLibrary.inFiles(activity.filesDir)
    private var layoutId = startLayout?.takeIf(layouts::exists)
    private var store = layouts.store(layoutId)
    private val settingsStore = ControlSettingsStore.inFiles(activity.filesDir)
    private var settings = settingsStore.load()
    private val padStore = PadSettingsStore.inFiles(activity.filesDir, gameDir)
    private var instancePad = padStore.instance()
    private var padListener: AutoCloseable? = null
    private val directPad = lazy { DirectPad(CallbackBridge.sGamepadButtonBuffer, CallbackBridge.sGamepadAxisBuffer) }
    private val direct by directPad
    private val gyro = GyroAim(sink)
    private val sensors = activity.getSystemService(SensorManager::class.java)
    private var gyroOn = false
    private var gyroAt = 0L
    private val d = resources.displayMetrics.density
    private val colors = ControlColors.from(activity)
    private val mcFont = minecraftTypeface(activity)
    val view = ControlsView(activity, sink)
    private val typing = TypingView()
    private val toolbarBar = FlowToolbar(activity)
    private var toolbarHidden = false
    private var popup: View? = null
    private val keyboardKeys = HashSet<Int>()
    private var recapture = false
    private var mouseBackAt = 0L
    private val touchpad = TouchpadDeltas()
    private var menuActive = false
    private var resolutionCommit: Runnable? = null
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { placeOverlay() }
    /** The performance monitor the menu toggles; set once the game overlay is attached. */
    var monitor: GameOverlay.Handle? = null
    /** True while the menu opened by two Backs is open: input goes to the menu, not the game. */
    val paused: Boolean get() = menuActive && popup != null
    private val gamepad = Gamepad(sink, cursorSpeed = 14 * d)
    /** The controller settings panel the menu, the Guide button and Select with Start open; set by the game window. */
    var controllerPanel: ControllerPanel? = null
    private var panel: ControllerPanel.Handle? = null
    /** True while the controller panel is open: the game gets no input and the controller drives the panel. */
    val panelOpen: Boolean get() = panel != null && popup != null
    /** The controller keyboard the game window shows when the game takes text with a controller in hand. */
    var padTextKeyboard: PadTextKeyboard? = null
    private var padKeyboard: PadTextKeyboard.Handle? = null
    /** True while the controller keyboard is open: the game gets only what it types. */
    val padKeyboardOpen: Boolean get() = padKeyboard != null
    /** True while a controller is the last input; touch or a real keyboard makes it false. */
    private var padLast = false
    /** LT and RT per controller while the controller keyboard is open. */
    private val padKeyTriggers = HashMap<Int, Pair<Gamepad.Trigger, Gamepad.Trigger>>()
    private val chord = PanelChord()
    private val chordTick = Runnable { deliverChord(chord.tick(SystemClock.uptimeMillis())) }
    /** Controllers seen here, so a change to some other input device lets nothing go. */
    private val padDevices = HashSet<Int>()
    /** The controller whose sticks and triggers play; another one takes over once it is used. */
    private var axisDevice: Int? = null
    /** R3 went down on a screen, where its release opens the controller keyboard. */
    private var thumbROnScreen = false
    private val inputManager = activity.getSystemService(InputManager::class.java)
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {}
        override fun onInputDeviceRemoved(deviceId: Int) = forgetDevice(deviceId)
        override fun onInputDeviceChanged(deviceId: Int) = forgetDevice(deviceId)
    }
    private var mouseButtons = 0
    private var gamepadFrameAt = 0L
    private var resetting = false
    private var editStartLayout: ControlLayout? = null
    private var editBeforeGesture: ControlLayout? = null
    private var pendingExport: Pair<ControlLayout, String>? = null
    private val undoStack = ArrayDeque<ControlLayout>()
    private val redoStack = ArrayDeque<ControlLayout>()

    private val grabListener = GrabListener { grabbing -> post { onGrab(grabbing) } }

    init {
        view.windowScale = windowScale
        view.onLayoutSet = {
            placeOverlay()
            if (view.editing) placeToolbar()
        }
        view.onEditStart = { if (view.editing) editBeforeGesture = view.layout }
        view.onDragEnd = {
            if (view.editing) {
                val before = editBeforeGesture
                editBeforeGesture = null
                if (before != null && before != view.layout) {
                    pushUndo(before)
                    buildToolbar()
                } else {
                    placeToolbar()
                }
            }
        }
        view.layout = store.load()
        view.onSpecial = ::special
        view.onSelection = { if (view.editing) buildToolbar() }
        view.onTypingKey = {
            typingAt = android.os.SystemClock.uptimeMillis()
            postDelayed({ if (!sink.grabbing) showKeyboard() }, 200)
        }
        gamepad.onTypingKey = { typingAt = android.os.SystemClock.uptimeMillis() }
        view.onMouse = ::mouse
        isFocusable = true
        isFocusableInTouchMode = true
        setOnCapturedPointerListener { _, e -> captured(e) }
        gyro.windowScale = windowScale
        applySettings(settings)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(typing, LayoutParams(1, 1))
        toolbarBar.setPadding(dp(8), dp(6), dp(8), dp(6))
        toolbarBar.background = rounded(colors.surfaceHigh, 28 * d)
        toolbarBar.clipToOutline = true
        toolbarBar.visibility = GONE
        addView(toolbarBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
        view.guiScaleOption = gameDir?.let(Hotbar::readGuiScale) ?: 0
    }

    /** Moves the FPS overlay, a sibling in the game's layer, to its spot in the layout. */
    private fun placeOverlay() {
        val overlay = (parent as? ViewGroup)?.findViewWithTag<View>(GameOverlay.VIEW_TAG)
        view.overlayShown = overlay?.visibility == View.VISIBLE
        if (overlay == null) return
        overlay.alpha = if (view.editing) 0f else 1f
        if (overlay.width > 0) view.overlaySize = SizeF(overlay.width.toFloat(), overlay.height.toFloat())
        val spot = view.layout.buttons.firstOrNull { it.kind == ControlKind.OVERLAY } ?: return
        val r = view.rectOf(spot)
        overlay.translationX = left + r.left - overlay.left
        overlay.translationY = top + r.top - overlay.top
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        CallbackBridge.addGrabListener(grabListener)
        CallbackBridge.onGamepadDirect = Runnable { post { release(); Log.i(TAG, "A controller mod reads the controller directly") } }
        padListener = PadSettingsStore.listen { post(::reloadPad) }
        inputManager?.registerInputDeviceListener(deviceListener, null)
        requestFocus()
        updateGyro()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        resolutionCommit?.let(::removeCallbacks)
        resolutionCommit = null
        CallbackBridge.removeGrabListener(grabListener)
        CallbackBridge.onGamepadDirect = null
        padListener?.close()
        padListener = null
        inputManager?.unregisterInputDeviceListener(deviceListener)
        removeCallbacks(chordTick)
        chord.reset()
        closePopup(animate = false, resume = false)
        closePadKeyboard()
        release()
        stopGamepadFrame()
        updateGyro()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            removeCallbacks(chordTick)
            chord.reset()
            release()
        } else if (canResumeToggles()) {
            view.resumeToggles()
        }
        updateGyro()
    }

    /** A controller went away or changed: whatever it held lets go, and its axes are read afresh. */
    internal fun forgetDevice(deviceId: Int) {
        PadAxes.forget(deviceId)
        chord.forget(deviceId)
        padKeyTriggers.remove(deviceId)
        if (!padDevices.remove(deviceId)) return
        if (axisDevice == deviceId) axisDevice = null
        gamepad.release()
        if (directPad.isInitialized()) direct.release()
        stopGamepadFrame()
    }

    /** The window's game resolution changed. */
    fun setWindowScale(scale: Float) {
        view.windowScale = scale
        gyro.windowScale = scale
    }

    /** Adjusts touch-to-game cursor mapping while the game surface is shifted above the soft keyboard. */
    fun setKeyboardOffset(offset: Int) {
        view.yOffset = offset.toFloat()
    }

    private fun applySettings(s: ControlSettings) {
        settings = s
        view.settings = s
        gamepad.settings = PadSettingsStore.resolve(s.pad, instancePad)
        gyro.sensitivity = s.gyroSensitivity
        gyro.smoothing = s.gyroSmoothing
        gyro.invertX = s.gyroInvertX
        gyro.invertY = s.gyroInvertY
        if (!s.hideForHardware) view.visibility = VISIBLE
        updateGyro()
    }

    /** Picks up controller settings saved by the panel, or by the launcher while the game was in the background. */
    private fun reloadPad() {
        instancePad = padStore.instance()
        val before = gamepad.settings
        applySettings(settings.copy(pad = padStore.global()))
        if (gamepad.settings != before) Log.i(TAG, "Controller settings now ${gamepad.settings}")
    }

    private fun changeSettings(transform: (ControlSettings) -> ControlSettings) {
        val next = transform(settings).clamped()
        applySettings(next)
        settingsStore.save(next)
    }

    // Gyro aiming

    private fun updateGyro() {
        val want = settings.gyro && isAttachedToWindow && hasWindowFocus()
        if (want == gyroOn) return
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        gyroOn = want && sensor != null
        if (gyroOn) sensors?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME) else sensors?.unregisterListener(this)
        gyroAt = 0L
        gyro.reset()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val dt = if (gyroAt == 0L) 0f else (e.timestamp - gyroAt) / 1e9f
        gyroAt = e.timestamp
        if (view.editing || popup != null || dt > 0.1f) return gyro.reset()
        @Suppress("DEPRECATION")
        gyro.sample(e.values[0], e.values[1], e.values[2], activity.windowManager.defaultDisplay.rotation, dt)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    // Controls hidden while a controller or mouse is used

    private fun hardwareUsed() {
        if (settings.hideForHardware && view.visibility == VISIBLE && !view.editing) {
            view.releaseAll()
            view.visibility = INVISIBLE
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (mouse(e)) return true
        } else if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            padLast = false
            if (view.visibility != VISIBLE) view.visibility = VISIBLE
        }
        return super.dispatchTouchEvent(e)
    }

    /** Lets go of every held input; for when the game window loses focus. */
    fun release() {
        view.releaseAll(keepToggles = true)
        gamepad.release()
        releaseKeyboardKeys()
        padKeyTriggers.clear()
        thumbROnScreen = false
        typingAt = 0L
        if (directPad.isInitialized()) direct.release()
        for (b in 0..4) if (mouseButtons and (1 shl b) != 0) sink.mouse(b, false)
        mouseButtons = 0
    }

    private fun canResumeToggles(): Boolean =
        !paused && !panelOpen && !padKeyboardOpen && popup == null && !view.editing

    /** Restores toggled keys after the window resumes when no menu or editor is open. */
    fun resume() {
        reloadPad()
        if (canResumeToggles()) view.resumeToggles()
    }

    private fun onGrab(grabbing: Boolean) {
        view.setGrabbing(grabbing)
        gamepad.onGrabChanged()
        startGamepadFrame()
        if (grabbing) {
            hideKeyboard()
            closePadKeyboard()
            view.guiScaleOption = gameDir?.let(Hotbar::readGuiScale) ?: 0
        } else {
            if (hasPointerCapture()) releasePointerCapture()
            // Chat and command keys open a screen that releases the mouse a frame or more later.
            if (android.os.SystemClock.uptimeMillis() - typingAt < 3000) {
                typingAt = 0
                showKeyboard()
            }
        }
    }

    private var typingAt = 0L

    // Controls menu and editor

    private fun special(code: Int, bounds: RectF) {
        when (code) {
            ControlKeys.KEYBOARD -> if (isKeyboardOpen() || padKeyboardOpen) { hideKeyboard(); closePadKeyboard() } else showKeyboard()
            ControlKeys.MENU -> showMenu(bounds)
            ControlKeys.HIDE_CONTROLS -> setLayout(view.layout.copy(hidden = !view.layout.hidden))
            ControlKeys.VIRTUAL_MOUSE -> changeSettings { it.copy(mouseMode = !it.mouseMode) }
        }
    }

    /** A physical keyboard key the window sent straight to the game, so a menu that opens can let it go. */
    fun keyboardKeySent(glfw: Int, down: Boolean) {
        if (down) keyboardKeys += glfw else keyboardKeys -= glfw
    }

    private fun releaseKeyboardKeys() {
        for (k in keyboardKeys) sink.key(k, false)
        keyboardKeys.clear()
    }

    /** Whether a Back now came from the mouse's back button rather than the phone's Back. */
    fun mouseBackJustUsed(now: Long): Boolean = MouseBack.justUsed(mouseBackAt, now)

    private fun showMenu(anchor: RectF) {
        view.releaseAll(keepToggles = true)
        gamepad.release()
        releaseKeyboardKeys()
        // A captured mouse sends nothing a menu can use; the capture comes back when the menu closes.
        if (hasPointerCapture()) {
            recapture = true
            releasePointerCapture()
        }
        val right = anchor.centerX() > width / 2
        val list = sheet()
        monitor?.let { m ->
            list.addView(switchRow(str(R.string.menu_performance_monitor), m.shown) { on -> m.setShown(on) })
        }
        list.addView(row(str(R.string.menu_keyboard)) { closePopup(); showKeyboard() })
        list.addView(switchRow(str(R.string.menu_mouse_mode), settings.mouseMode) { on -> changeSettings { it.copy(mouseMode = on) } })
        if (sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
            list.addView(switchRow(str(R.string.menu_gyro), settings.gyro) { on -> changeSettings { it.copy(gyro = on) } })
        }
        list.addView(row(str(R.string.controls_edit)) { closePopup(resume = false); startEditing() })
        list.addView(row(str(R.string.menu_layout), layoutName(layoutId)) { showLayouts(right) })
        val hidden = view.layout.hidden
        list.addView(row(str(if (hidden) R.string.controls_show else R.string.controls_hide)) {
            closePopup(resume = hidden)
            setLayout(view.layout.copy(hidden = !hidden))
        })
        list.addView(row(str(R.string.menu_settings)) { showSettings(right) })
        if (controllerPanel != null && instanceId != null && gameDir != null) {
            list.addView(row(str(R.string.menu_controller)) { openPanel() })
        }
        if (window != null) {
            list.addView(row(str(R.string.menu_resolution), resolutionText(window.resolution)) { showResolution(right) })
            list.addView(row(str(R.string.menu_log)) { showLog() })
            list.addView(row(str(R.string.menu_quit)) { confirmQuit() })
        }
        menuActive = true
        showSheet(list, right)
    }

    /** The right-side menu, as the menu button opens it; two quick Backs open it too, and it holds the game still. */
    fun showSideMenu() {
        showMenu(RectF(width.toFloat(), 0f, width.toFloat(), 0f))
    }

    private fun layoutName(id: String?): String =
        id?.let { layouts.list().firstOrNull { l -> l.id == it }?.name } ?: str(R.string.controls_layout_default)

    /** The saved layouts to switch to for this session, and a way to save the current one as a new layout. */
    private fun showLayouts(right: Boolean) {
        val list = sheet()
        val inUse = str(R.string.controls_layout_in_use)
        list.addView(row(str(R.string.controls_layout_default), inUse.takeIf { layoutId == null }) { switchLayout(null) })
        for (l in layouts.list()) {
            list.addView(row(l.name, inUse.takeIf { layoutId == l.id }) { switchLayout(l.id) })
        }
        list.addView(row(str(R.string.controls_layout_save_new)) {
            val name = layouts.freeName { context.getString(R.string.controls_layout_numbered, it) }
            useLayout(layouts.create(name, view.layout).id)
            showLayouts(right)
        })
        list.addView(row(str(R.string.controls_layout_share), layoutName(layoutId)) { shareLayout() })
        list.addView(row(str(R.string.controls_export_save)) { saveLayoutToFile() })
        showSheet(list, right)
    }

    private fun switchLayout(id: String?) {
        closePopup()
        useLayout(id)
    }

    private fun useLayout(id: String?) {
        if (id == layoutId) return
        view.releaseAll()
        layoutId = id
        store = layouts.store(id)
        view.layout = store.load()
    }

    private fun showSettings(right: Boolean) {
        val list = sheet()
        val s = settings
        list.addView(valueSlider(str(R.string.settings_long_press), s.longPressMs.toFloat(), 100f, 1000f,
            { context.getString(R.string.settings_long_press_value, it.roundToInt()) },
            snap = { ((it / 50f).roundToInt() * 50).toFloat() }) { v ->
            changeSettings { it.copy(longPressMs = v.roundToInt()) }
        })
        list.addView(switchRow(str(R.string.settings_gestures), s.gestures) { on -> changeSettings { it.copy(gestures = on) } })
        list.addView(valueSlider(str(R.string.settings_button_size), s.buttonScale, 0.8f, 2.5f, ::percent) { v -> changeSettings { it.copy(buttonScale = v) } })
        list.addView(valueSlider(str(R.string.settings_mouse_speed), s.mouseSpeed, 0.25f, 3f, ::percent) { v -> changeSettings { it.copy(mouseSpeed = v) } })
        list.addView(valueSlider(str(R.string.settings_cursor_size), s.cursorSize, 0.25f, 3f, ::percent) { v -> changeSettings { it.copy(cursorSize = v) } })
        list.addView(valueSlider(str(R.string.settings_gyro_sensitivity), s.gyroSensitivity, 0.25f, 3f, ::percent) { v -> changeSettings { it.copy(gyroSensitivity = v) } })
        list.addView(valueSlider(str(R.string.settings_gyro_smoothing), s.gyroSmoothing, 0f, 0.9f, ::percent) { v -> changeSettings { it.copy(gyroSmoothing = v) } })
        list.addView(switchRow(str(R.string.settings_gyro_invert_x), s.gyroInvertX) { on -> changeSettings { it.copy(gyroInvertX = on) } })
        list.addView(switchRow(str(R.string.settings_gyro_invert_y), s.gyroInvertY) { on -> changeSettings { it.copy(gyroInvertY = on) } })
        val halves = BlockedHalf.entries
        fun halfName(h: BlockedHalf) = str(when (h) {
            BlockedHalf.NONE -> R.string.settings_blocked_none
            BlockedHalf.LEFT -> R.string.settings_blocked_left
            BlockedHalf.RIGHT -> R.string.settings_blocked_right
        })
        lateinit var blockRow: LinearLayout
        blockRow = row(str(R.string.settings_blocked), halfName(s.blockedHalf)) {
            val next = halves[(halves.indexOf(settings.blockedHalf) + 1) % halves.size]
            changeSettings { it.copy(blockedHalf = next) }
            (blockRow.getChildAt(1) as TextView).text = halfName(next)
        }
        list.addView(blockRow)
        list.addView(switchRow(str(R.string.settings_cluster_scoreboard), s.clusterClearsScoreboard) { on -> changeSettings { it.copy(clusterClearsScoreboard = on) } })
        list.addView(switchRow(str(R.string.settings_hide_hardware), s.hideForHardware) { on -> changeSettings { it.copy(hideForHardware = on) } })
        showSheet(list, right)
    }

    private fun resolutionText(scale: Float): String {
        val w = GameActivity.friendly(width, scale)
        val h = GameActivity.friendly(height, scale)
        return context.getString(R.string.resolution_value, (scale * 100).roundToInt(), w, h)
    }

    private fun showResolution(right: Boolean) {
        val win = window ?: return
        val list = sheet()
        var pending = win.resolution
        resolutionCommit?.let(::removeCallbacks)
        val commit = Runnable {
            resolutionCommit = null
            if (pending != win.resolution) win.setResolution(pending)
        }
        resolutionCommit = commit
        list.addView(valueSlider(str(R.string.menu_resolution), win.resolution, 0.25f, 1f, ::resolutionText,
            snap = { (it * 20).roundToInt() / 20f }) { v ->
            pending = v
            removeCallbacks(commit)
            postDelayed(commit, 400)
        })
        showSheet(list, right)
    }

    private fun showLog() {
        val file = window?.logFile
        val card = card()
        val text = TextView(context).apply {
            typeface = mcFont
            textSize = 11f
            setTextColor(colors.onSurface)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(context).apply { addView(text) }
        fun load() {
            text.text = runCatching { file?.takeIf { it.isFile }?.let(::tail) }.getOrNull()?.ifEmpty { null } ?: str(R.string.menu_log_empty)
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        load()
        val bar = LinearLayout(context).apply {
            gravity = Gravity.END
            setPadding(dp(8), 0, dp(8), 0)
            addView(chip(str(R.string.menu_refresh)) { load() })
            addView(chip(str(R.string.controls_done), filled = true) { closePopup() })
        }
        card.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        card.addView(bar)
        val c = view.contentBounds()
        val cw = if (c.width() > 0f) c.width() else width.toFloat()
        val ch = if (c.height() > 0f) c.height() else height.toFloat()
        showPopup(card, LayoutParams((cw * 0.9f).roundToInt(), (ch * 0.9f).roundToInt(), Gravity.CENTER))
    }

    private fun confirmQuit() {
        val win = window ?: return
        val card = card()
        card.addView(TextView(context).apply {
            text = str(R.string.menu_quit_confirm)
            textSize = 15f
            typeface = mcFont
            setTextColor(colors.onSurface)
            setPadding(dp(24), dp(16), dp(24), dp(8))
        })
        card.addView(LinearLayout(context).apply {
            gravity = Gravity.END
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(chip(str(R.string.controls_cancel)) { closePopup() })
            addView(chip(str(R.string.menu_quit), filled = true) { closePopup(); win.quit() })
        })
        val c = view.contentBounds()
        val cw = if (c.width() > 0f) c.width() else width.toFloat()
        showPopup(card, LayoutParams(dp(400).coerceAtMost((cw * 0.9f).roundToInt()), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun sheet() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    /** A side sheet on the side of the menu button, scrolling when it is taller than the screen. */
    private fun showSheet(content: LinearLayout, right: Boolean) {
        val card = card()
        card.addView(ScrollView(context).apply { addView(content) })
        val c = view.contentBounds()
        val cw = if (c.width() > 0f) c.width() else width.toFloat()
        val lp = LayoutParams(dp(360).coerceAtMost((cw * 0.6f).roundToInt()), LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or if (right) Gravity.END else Gravity.START)
        lp.setMargins(dp(12), dp(12), dp(12), dp(12))
        showPopup(card, lp)
    }

    fun startEditing() {
        release()
        editStartLayout = view.layout
        editBeforeGesture = null
        undoStack.clear()
        redoStack.clear()
        view.editing = true
        resetting = false
        toolbarHidden = false
        toolbarBar.visibility = VISIBLE
        buildToolbar()
    }

    private fun stopEditing() {
        view.editing = false
        editStartLayout = null
        editBeforeGesture = null
        undoStack.clear()
        redoStack.clear()
        toolbarHidden = false
        toolbarBar.visibility = GONE
        closePopup()
        store.save(view.layout)
    }

    private fun pushUndo(snapshot: ControlLayout) {
        if (undoStack.lastOrNull() == snapshot) return
        if (undoStack.size >= MAX_UNDO_STEPS) undoStack.removeFirst()
        undoStack.addLast(snapshot)
        redoStack.clear()
    }

    private fun commitEdit(next: ControlLayout, keepSelection: Boolean = true) {
        val current = view.layout
        val normalized = next.normalized()
        if (normalized == current) return
        pushUndo(current)
        val selId = if (keepSelection) view.selectedId else null
        view.layout = normalized
        view.select(selId?.takeIf { id -> view.layout.buttons.any { it.id == id } })
        buildToolbar()
    }

    internal fun undoEdit() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeLast()
        redoStack.addLast(view.layout)
        val selId = view.selectedId
        view.layout = prev
        view.select(selId?.takeIf { id -> view.layout.buttons.any { it.id == id } })
        buildToolbar()
    }

    internal fun redoEdit() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeLast()
        if (undoStack.size >= MAX_UNDO_STEPS) undoStack.removeFirst()
        undoStack.addLast(view.layout)
        val selId = view.selectedId
        view.layout = next
        view.select(selId?.takeIf { id -> view.layout.buttons.any { it.id == id } })
        buildToolbar()
    }

    internal fun resetChanges() {
        val start = editStartLayout ?: return
        commitEdit(start, keepSelection = true)
    }

    private fun setLayout(layout: ControlLayout) {
        view.layout = layout
        store.save(layout)
    }

    private fun buildToolbar() {
        toolbarBar.removeAllViews()
        val sel = view.selected
        if (toolbarHidden) {
            toolbarBar.setPadding(0, 0, 0, 0)
            toolbarBar.background = rounded(colors.surfaceHigh, 24 * d)
            toolbarBar.addItem(toolbarToggle())
            placeToolbar()
            return
        }
        toolbarBar.setPadding(dp(8), dp(2), dp(8), dp(2))
        toolbarBar.background = rounded(colors.surfaceHigh, 28 * d)
        val toggle = toolbarToggle()
        toolbarBar.addItem(toggle) { t ->
            val g = (2f * t * d).roundToInt()
            (toggle.layoutParams as ViewGroup.MarginLayoutParams).setMargins(g, 0, g, 0)
        }
        when {
            resetting -> {
                addToolbarLabel(context.getString(R.string.controls_reset_confirm))
                addToolbarChip(context.getString(R.string.controls_cancel)) { resetting = false; buildToolbar() }
                addToolbarChip(context.getString(R.string.controls_reset), filled = true) {
                    resetting = false
                    commitEdit(DefaultLayout.layout.copy(name = view.layout.name), keepSelection = false)
                }
            }
            sel == null -> {
                val hasHistory = undoStack.isNotEmpty() || redoStack.isNotEmpty()
                if (hasHistory) {
                    addToolbarChip(context.getString(R.string.controls_undo), enabled = undoStack.isNotEmpty()) { undoEdit() }
                    addToolbarChip(context.getString(R.string.controls_redo), enabled = redoStack.isNotEmpty()) { redoEdit() }
                }
                if (editStartLayout != null && view.layout != editStartLayout) {
                    addToolbarChip(context.getString(R.string.controls_reset_changes)) { resetChanges() }
                }
                addToolbarChip(context.getString(R.string.controls_add)) { pickKey { code -> addButton(code) } }
                addToolbarChip(context.getString(R.string.controls_import)) { importLayout() }
                addToolbarChip(context.getString(R.string.controls_export)) { showExport() }
                addToolbarChip(context.getString(R.string.controls_reset)) { resetting = true; buildToolbar() }
                var lookBefore: ControlLayout? = null
                addToolbarSlider(
                    context.getString(R.string.controls_look_speed),
                    view.layout.lookSpeed,
                    0.2f,
                    3f,
                    onStart = { lookBefore = view.layout },
                    onStop = {
                        val before = lookBefore
                        lookBefore = null
                        if (before != null && before != view.layout) {
                            pushUndo(before)
                            buildToolbar()
                        }
                    },
                ) {
                    view.layout = view.layout.copy(lookSpeed = it)
                }
                addToolbarChip(context.getString(R.string.controls_done), filled = true) { stopEditing() }
            }
            else -> {
                if (undoStack.isNotEmpty() || redoStack.isNotEmpty()) {
                    addToolbarChip(context.getString(R.string.controls_undo), enabled = undoStack.isNotEmpty()) { undoEdit() }
                    addToolbarChip(context.getString(R.string.controls_redo), enabled = redoStack.isNotEmpty()) { redoEdit() }
                }
                if (sel.kind == ControlKind.BUTTON) {
                    addToolbarChip(keyTitle(sel.keys)) {
                        pickKey { code -> commitReplace(sel.copy(keys = listOf(code), label = null)) }
                    }
                    if (sel.keys.none { it in ControlKeys.specials }) {
                        addToolbarChip(context.getString(if (sel.toggle) R.string.controls_toggle else R.string.controls_hold)) {
                            commitReplace(sel.copy(toggle = !sel.toggle))
                        }
                    }
                }
                if (sel.kind == ControlKind.BUTTON) addToolbarChip(context.getString(R.string.controls_style)) { showButtonStyle(sel.id) }
                if (sel.kind == ControlKind.JOYSTICK) {
                    addToolbarChip(onOff(R.string.controls_forward_lock, sel.forwardLock)) {
                        commitReplace(sel.copy(forwardLock = !sel.forwardLock))
                    }
                }
                if (sel.kind == ControlKind.OVERLAY) {
                    addToolbarLabel(context.getString(R.string.controls_fps_overlay))
                    addToolbarChip(context.getString(R.string.controls_done), filled = true) { stopEditing() }
                    placeToolbar()
                    return
                }
                val shown = when {
                    sel.showInGame && sel.showInMenus -> R.string.controls_show_both
                    sel.showInMenus -> R.string.controls_show_menus
                    else -> R.string.controls_show_game
                }
                addToolbarChip(context.getString(shown)) {
                    view.layout.nextShowIn(sel)?.let(::commitReplace)
                }
                var opacityBefore: ControlLayout? = null
                addToolbarSlider(
                    context.getString(R.string.controls_opacity),
                    sel.opacity,
                    0.1f,
                    1f,
                    onStart = { opacityBefore = view.layout },
                    onStop = {
                        val before = opacityBefore
                        opacityBefore = null
                        if (before != null && before != view.layout) {
                            pushUndo(before)
                            buildToolbar()
                        }
                    },
                ) {
                    view.selected?.let { b -> view.replace(b.copy(opacity = it)) }
                }
                val lastMenu = !view.layout.copy(buttons = view.layout.buttons.filterNot { it.id == sel.id }).reachesMenu
                if (!lastMenu) addToolbarChip(context.getString(R.string.controls_delete)) {
                    commitEdit(view.layout.copy(buttons = view.layout.buttons.filterNot { it.id == sel.id }), keepSelection = false)
                }
                addToolbarChip(context.getString(R.string.controls_done), filled = true) { stopEditing() }
            }
        }
        placeToolbar()
    }

    private fun commitReplace(button: ControlButton) {
        commitEdit(view.layout.copy(buttons = view.layout.buttons.map { if (it.id == button.id) button else it }))
    }

    /** Places the toolbar centered along the top edge inside display cutouts. */
    private fun placeToolbar() {
        val lp = toolbarBar.layoutParams as LayoutParams
        val margin = dp(12)
        val c = view.contentBounds()
        val hasBounds = width > 0 && height > 0 && c.width() > 0f && c.height() > 0f
        val cutLeft = if (hasBounds) c.left.roundToInt() else 0
        val cutTop = if (hasBounds) c.top.roundToInt() else 0
        val cutRight = if (hasBounds) max(0, width - c.right.roundToInt()) else 0
        val cutBottom = if (hasBounds) max(0, height - c.bottom.roundToInt()) else 0
        // Same inset on both sides so the bar centers on the screen, not on the area left of a side cutout.
        val side = margin + max(cutLeft, cutRight)
        val gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        if (lp.leftMargin == side && lp.rightMargin == side && lp.topMargin == margin + cutTop &&
            lp.bottomMargin == margin + cutBottom && lp.gravity == gravity) return
        lp.setMargins(side, margin + cutTop, side, margin + cutBottom)
        lp.gravity = gravity
        toolbarBar.layoutParams = lp
    }

    /** The selected button's shape, in a card over the editor. */
    internal fun showButtonStyle(id: String) {
        val b = view.layout.buttons.firstOrNull { it.id == id } ?: return
        val card = card()
        card.addView(label(context.getString(R.string.controls_shape)).apply { setPadding(dp(24), dp(12), dp(24), dp(8)) })
        val shapes = LinearLayout(context).apply { setPadding(dp(20), 0, dp(20), dp(8)) }
        for ((shape, name) in SHAPES) {
            shapes.addView(shapeSwatch(shape, shape == b.shape, context.getString(name)) {
                view.layout.buttons.firstOrNull { it.id == id }?.let { commitReplace(it.copy(shape = shape)) }
                showButtonStyle(id)
            })
        }
        card.addView(shapes)
        showPopup(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun shapeSwatch(shape: ButtonShape, chosen: Boolean, name: String, onClick: () -> Unit): View {
        val ring = if (chosen) colors.primary else colors.outline
        return object : View(context) {
            private val r = RectF()

            override fun onDraw(canvas: Canvas) {
                val inset = dp(8).toFloat()
                r.set(inset, inset, width - inset, height - inset)
                BlockSkin.drawButton(canvas, r, null, null, false, 1f, shape = shape)
            }
        }.apply {
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setStroke(if (chosen) dp(3) else dp(1), ring)
            }
            contentDescription = name
            isSelected = chosen
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        }
    }

    private fun onOff(title: Int, on: Boolean) =
        context.getString(title, context.getString(if (on) R.string.controls_on else R.string.controls_off))

    private fun addButton(code: Int) {
        val size = 56f
        val c = view.contentBounds()
        val left = (c.width() - size * d) / 2f
        val top = (c.height() - size * d) / 2f
        val b = ControlButton("b" + UUID.randomUUID().toString().take(8), listOf(code), width = size, height = size,
            showInMenus = code == ControlKeys.MENU || code == ControlKeys.KEYBOARD, showInGame = code != ControlKeys.KEYBOARD)
            .movedTo(left, top, c.width(), c.height(), d)
        pushUndo(view.layout)
        view.add(b)
    }

    private fun keyTitle(keys: List<Int>): String {
        val code = keys.firstOrNull() ?: return "?"
        val action = ControlKeys.choice(code)?.action
        return if (action != null) context.getString(actionName(action)) else ControlKeys.name(code)
    }

    private fun pickKey(onPick: (Int) -> Unit) {
        val card = card()
        card.addView(label(context.getString(R.string.controls_pick_key)).apply { setPadding(dp(24), dp(16), dp(24), dp(8)); textSize = 20f })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (c in ControlKeys.choices) {
            val title = c.action?.let { context.getString(actionName(it)) } ?: c.name
            val sub = if (c.action != null && c.code > 0) c.name else null
            list.addView(row(title, sub) { closePopup(); onPick(c.code) })
        }
        val scroll = ScrollView(context).apply { addView(list); isVerticalScrollBarEnabled = true }
        card.addView(scroll, LinearLayout.LayoutParams(dp(320), LinearLayout.LayoutParams.WRAP_CONTENT))
        val c = view.contentBounds()
        val ch = if (c.height() > 0f) c.height() else height.toFloat()
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, (ch * 0.86f).roundToInt(), Gravity.CENTER)
        showPopup(card, lp)
    }

    /** Drops touches once the popup starts fading out so closing rows cannot fire twice. */
    private open class PopupScrim(context: android.content.Context) : FrameLayout(context) {
        var closing = false

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
            if (closing) false else super.dispatchTouchEvent(ev)
    }

    /** Holds the controller panel at [PANEL_SHARE] of the window on each side, whatever the window's size. */
    private class PanelScrim(context: android.content.Context) : PopupScrim(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            for (i in 0 until childCount) {
                getChildAt(i).layoutParams.apply {
                    width = (w * PANEL_SHARE).roundToInt()
                    height = (h * PANEL_SHARE).roundToInt()
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    // Controller panel

    private fun openPanel() {
        val factory = controllerPanel ?: return
        val id = instanceId ?: return
        val dir = gameDir ?: return
        if (panelOpen) return
        closePopup(animate = false, resume = false)
        closePadKeyboard()
        release()
        if (hasPointerCapture()) releasePointerCapture()
        hideKeyboard()
        val handle = runCatching { factory.open(activity, id, dir) { post { if (panelOpen) closePopup() } } }
            .onFailure { Log.e(TAG, "The controller panel failed to open", it) }.getOrNull() ?: return
        val radius = 28 * d
        val content = handle.view.apply {
            isClickable = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, radius)
            }
            clipToOutline = true
        }
        val scrim = PanelScrim(context)
        scrim.setBackgroundColor(0x99000000.toInt())
        scrim.setOnClickListener { closePopup() }
        scrim.addView(content, LayoutParams(0, 0, Gravity.CENTER))
        panel = handle
        popup = scrim
        menuActive = true
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (ValueAnimator.areAnimatorsEnabled()) {
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(150L).start()
        }
        content.requestFocus()
    }

    private fun togglePanel() {
        if (panelOpen) closePopup() else openPanel()
    }

    /**
     * Controller keys that open and close the panel, and B inside it, before anything else sees them, the controller
     * keyboard included. Returns true when the key was used here. Select and Start wait a moment, see [PanelChord];
     * any other button lets a waiting one go first and returns false.
     */
    fun panelKey(e: KeyEvent): Boolean {
        if (controllerPanel == null || instanceId == null || gameDir == null) return false
        val code = e.keyCode
        if (!isPad(e)) return false
        if (panelOpen && code == KeyEvent.KEYCODE_BUTTON_B) {
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) back()
            return true
        }
        val chordKey = code == KeyEvent.KEYCODE_BUTTON_SELECT || code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_BUTTON_MODE
        if (!chordKey) {
            if (e.repeatCount == 0) chord.flush(e.deviceId).takeIf { it.isNotEmpty() }?.let(::deliverChord)
            return false
        }
        padDevices += e.deviceId
        if (e.repeatCount > 0) return true
        if (e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return true
        if (!panelOpen) hardwareUsed()
        deliverChord(chord.key(code, e.action == KeyEvent.ACTION_DOWN, e.eventTime, e.deviceId))
        return true
    }

    private fun deliverChord(out: List<PanelChord.Out>) {
        for (o in out) when (o) {
            PanelChord.Out.Toggle -> togglePanel()
            is PanelChord.Out.Key -> when {
                padKeyboardOpen -> padKeyboardKey(padKey(o))
                !panelOpen && !paused -> padButton(o.keyCode, o.down, o.device)
            }
        }
        removeCallbacks(chordTick)
        chord.deadline?.let { postDelayed(chordTick, (it - SystemClock.uptimeMillis()).coerceAtLeast(0)) }
    }

    private fun padKey(o: PanelChord.Out.Key): KeyEvent {
        val now = SystemClock.uptimeMillis()
        return KeyEvent(now, now, if (o.down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, o.keyCode, 0, 0, o.device, 0, 0, InputDevice.SOURCE_GAMEPAD)
    }

    private fun padButton(keyCode: Int, down: Boolean, device: Int) {
        if (CallbackBridge.gamepadDirect) direct.button(keyCode, down) else gamepad.button(keyCode, down, device)
    }

    private fun showPopup(card: View, lp: LayoutParams) {
        val mini = menuActive
        closePopup(animate = false, resume = false)
        menuActive = mini
        val scrim = PopupScrim(context)
        scrim.setBackgroundColor(0x52000000)
        val c = view.contentBounds()
        if (width > 0 && height > 0 && c.width() > 0f && c.height() > 0f) {
            scrim.setPadding(
                c.left.roundToInt(),
                c.top.roundToInt(),
                max(0, width - c.right.roundToInt()),
                max(0, height - c.bottom.roundToInt()),
            )
        }
        scrim.setOnClickListener { closePopup() }
        scrim.isFocusable = false
        card.isClickable = true
        card.isFocusable = false
        scrim.addView(card, lp)
        popup = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        firstFocusable(card)?.requestFocus()
        if (ValueAnimator.areAnimatorsEnabled()) {
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(150L).start()
            val slideX = when {
                lp.gravity and Gravity.END == Gravity.END -> dp(24).toFloat()
                lp.gravity and Gravity.START == Gravity.START -> -dp(24).toFloat()
                else -> 0f
            }
            if (slideX != 0f) {
                card.translationX = slideX
                card.animate().translationX(0f).setDuration(180L).start()
            }
        }
    }

    private fun closePopup(animate: Boolean = true, resume: Boolean = true) {
        val old = popup
        popup = null
        menuActive = false
        panel?.let { p ->
            panel = null
            runCatching { p.close() }.onFailure { Log.w(TAG, "The controller panel failed to close", it) }
            requestFocus()
        }
        if (old != null) {
            (old as? PopupScrim)?.closing = true
            if (old.hasFocus()) {
                (old as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                requestFocus()
            }
            if (animate && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
                old.animate().alpha(0f).setDuration(120L).withEndAction { removeView(old) }.start()
            } else {
                removeView(old)
            }
        }
        if (resume && !view.editing) view.resumeToggles()
        if (recapture && resume && !view.editing) {
            recapture = false
            if (sink.grabbing && hasWindowFocus() && !hasPointerCapture()) {
                requestFocus()
                requestPointerCapture()
            }
        }
    }

    // Export and import

    /** Share and save-to-file for the layout as it is now, edits included, in a card over the editor. */
    internal fun showExport() {
        val card = card()
        card.addView(row(str(R.string.controls_export_share)) { shareLayout() })
        card.addView(row(str(R.string.controls_export_save)) { saveLayoutToFile() })
        showPopup(card, LayoutParams(dp(280), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun shareLayout() {
        closePopup()
        if (!LayoutShare.send(activity, view.layout, layoutName(layoutId), str(R.string.controls_layout_share))) {
            Toast.makeText(activity, R.string.controls_layout_share_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun saveLayoutToFile() {
        closePopup()
        val name = layoutName(layoutId)
        pendingExport = view.layout to name
        runCatching { activity.startActivityForResult(LayoutShare.saveIntent(name), REQUEST_EXPORT) }.onFailure {
            pendingExport = null
            Log.w(TAG, "No document picker", it)
            Toast.makeText(activity, R.string.controls_export_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun importLayout() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { activity.startActivityForResult(intent, REQUEST_IMPORT) }.onFailure { Log.w(TAG, "No document picker", it) }
    }

    /** Called by the Activity with the result of the import picker. Returns false for other requests. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode == REQUEST_EXPORT) {
            val (layout, name) = pendingExport ?: return true
            pendingExport = null
            val uri = data?.data
            if (resultCode == Activity.RESULT_OK && uri != null) saveTo(uri, layout, name)
            return true
        }
        if (requestCode != REQUEST_IMPORT) return false
        val uri: Uri = data?.data ?: return true
        if (resultCode != Activity.RESULT_OK) return true
        val c = view.contentBounds()
        val resolver = activity.contentResolver
        Thread({
            val result = runCatching {
                val text = readCapped(resolver.openInputStream(uri)!!)
                if (ControlLayoutStore.savedByNewer(text)) throw NewerLayoutException()
                ControlLayoutStore.decode(text)?.let { PojavLayoutImport.Result(it, it.buttons.size, 0) }
                    ?: PojavLayoutImport.read(text, c.width(), c.height(), d)
            }.onFailure { Log.w(TAG, "Import failed", it) }
            post { applyImport(result) }
        }, "PlControlsImport").start()
        return true
    }

    private fun saveTo(uri: Uri, layout: ControlLayout, name: String) {
        val resolver = activity.contentResolver
        Thread({
            val ok = runCatching { LayoutShare.writeTo(resolver.openOutputStream(uri)!!, layout, name) }
                .onFailure { Log.w(TAG, "Saving the layout failed", it) }.isSuccess
            post {
                Toast.makeText(activity, if (ok) R.string.controls_export_saved else R.string.controls_export_save_failed, Toast.LENGTH_SHORT).show()
            }
        }, "PlControlsExport").start()
    }

    private fun applyImport(read: Result<PojavLayoutImport.Result>) {
        val result = read.getOrElse { e ->
            val msg = if (e is NewerLayoutException) R.string.controls_import_newer else R.string.controls_import_failed
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
            return
        }
        val imported = result.layout.copy(lookSpeed = view.layout.lookSpeed, name = view.layout.name)
        if (view.editing) {
            commitEdit(imported, keepSelection = false)
        } else {
            view.layout = imported
            view.select(null)
            startEditing()
        }
        val msg = if (result.skipped > 0) context.getString(R.string.controls_imported_skipped, result.imported, result.skipped)
        else context.getString(R.string.controls_imported, result.imported)
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }

    // Soft keyboard

    private fun showKeyboard() {
        if (padLast && openPadKeyboard()) return
        typing.requestFocus()
        activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(typing, 0)
    }

    private fun hideKeyboard() {
        if (!typing.hasFocus()) return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(typing.windowToken, 0)
        requestFocus()
    }

    // Controller keyboard

    private val padOutput = object : PadTextKeyboard.Output {
        override fun type(text: String) = text.forEach { sink.char(it) }
        override fun backspace() = sink.char('\b')
        override fun enter() = sink.char('\n')
        override fun cursor(left: Boolean) {
            val key = if (left) LwjglGlfwKeycode.GLFW_KEY_LEFT.toInt() else LwjglGlfwKeycode.GLFW_KEY_RIGHT.toInt()
            sink.key(key, true)
            sink.key(key, false)
        }
    }

    /** Opens the controller keyboard at the top of the game, where it leaves the chat line in sight. */
    private fun openPadKeyboard(): Boolean {
        if (padKeyboardOpen) return true
        val factory = padTextKeyboard ?: return false
        if (panelOpen || popup != null) return false
        val handle = runCatching { factory.open(activity, padOutput) { post { closePadKeyboard() } } }
            .onFailure { Log.e(TAG, "The controller keyboard failed to open", it) }.getOrNull() ?: return false
        hideKeyboard()
        release()
        padKeyboard = handle
        padKeyTriggers.clear()
        addView(handle.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        return true
    }

    private fun closePadKeyboard() {
        val handle = padKeyboard ?: return
        padKeyboard = null
        removeView(handle.view)
        runCatching { handle.close() }.onFailure { Log.w(TAG, "The controller keyboard failed to close", it) }
    }

    /**
     * Controller keys while the controller keyboard is open: all of them go to it. Returns false when it is closed.
     * LT and RT count as one press however the controller sends them, as a button, an axis or both, so a DualSense
     * changes the keyboard's page once per pull.
     */
    fun padKeyboardKey(e: KeyEvent): Boolean {
        val handle = padKeyboard ?: return false
        if (!isPad(e)) return false
        padDevices += e.deviceId
        val left = e.keyCode == KeyEvent.KEYCODE_BUTTON_L2
        if (left || e.keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
            if (e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return true
            val (l, r) = padKeyTriggers.getOrPut(e.deviceId) { Gamepad.Trigger() to Gamepad.Trigger() }
            val t = if (left) l else r
            if (t.digital(e.action == KeyEvent.ACTION_DOWN)) handle.key(e)
            return true
        }
        handle.key(e)
        return true
    }

    /** Stick and trigger moves while the controller keyboard is open; the triggers become LT and RT for it. */
    fun padKeyboardMotion(e: MotionEvent): Boolean {
        val handle = padKeyboard ?: return false
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.actionMasked != MotionEvent.ACTION_MOVE) return false
        padDevices += e.deviceId
        val s = PadAxes.read(e)
        val (l, r) = padKeyTriggers.getOrPut(e.deviceId) { Gamepad.Trigger() to Gamepad.Trigger() }
        if (l.analog(s.lt)) handle.key(triggerKey(e, KeyEvent.KEYCODE_BUTTON_L2, l.pressed))
        if (r.analog(s.rt)) handle.key(triggerKey(e, KeyEvent.KEYCODE_BUTTON_R2, r.pressed))
        return true
    }

    private fun triggerKey(e: MotionEvent, code: Int, down: Boolean) = KeyEvent(
        e.downTime, e.eventTime, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0, e.deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD,
    )

    private fun isPad(e: KeyEvent) =
        e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK) || Gamepad.isPadButton(e.keyCode)

    private fun isKeyboardOpen(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    } else {
        typing.hasFocus()
    }

    /** Text from the soft keyboard goes to the game one character at a time. */
    private inner class TypingView : View(activity) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor() = true

        override fun onCreateInputConnection(out: EditorInfo): InputConnection {
            out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_SEND
            return object : BaseInputConnection(this, false) {
                override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                    text.forEach { sink.char(it) }
                    return true
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    repeat(beforeLength.coerceAtLeast(1)) { sink.char('\b') }
                    return true
                }

                override fun performEditorAction(editorAction: Int): Boolean {
                    sink.char('\n')
                    return true
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.action != KeyEvent.ACTION_DOWN) return true
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> sink.char('\b')
                        KeyEvent.KEYCODE_ENTER -> sink.char('\n')
                        else -> event.unicodeChar.takeIf { it != 0 }?.let { sink.char(it.toChar()) }
                    }
                    return true
                }
            }
        }
    }

    // Physical mouse and controllers

    /** Mouse, trackpad and controller input from the Activity. Returns true when it was used. */
    fun onGeneric(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_JOYSTICK) && e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (axisDevice == e.deviceId) {
                axisDevice = null
                if (CallbackBridge.gamepadDirect) direct.axes(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) else gamepad.axes(PadAxes.State())
            }
            return true
        }
        if (e.isFromSource(InputDevice.SOURCE_JOYSTICK) && e.actionMasked == MotionEvent.ACTION_MOVE) {
            padDevices += e.deviceId
            val s = PadAxes.read(e)
            val engaged = gamepad.engaged(s)
            if (!takesAxes(e.deviceId, engaged)) return true
            if (CallbackBridge.gamepadDirect) {
                direct.axes(s.lx, s.ly, s.rx, s.ry, s.lt, s.rt, s.hatX, s.hatY)
                if (engaged) padUsed()
                return true
            }
            if (gamepad.axes(s) || engaged) padUsed()
            startGamepadFrame()
            return true
        }
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(e)
        return false
    }

    /** Whether [deviceId]'s axes play: an idle or drifting second controller never moves the one in use. */
    private fun takesAxes(deviceId: Int, engaged: Boolean): Boolean {
        if (axisDevice == deviceId) return true
        if (!engaged && axisDevice != null) return false
        axisDevice = deviceId
        return true
    }

    private fun padUsed() {
        hardwareUsed()
        padLast = true
    }

    private fun startGamepadFrame() {
        if (gamepad.moving && gamepadFrameAt == 0L) {
            gamepadFrameAt = System.nanoTime()
            Choreographer.getInstance().postFrameCallback(gamepadFrame)
        }
    }

    private fun stopGamepadFrame() {
        Choreographer.getInstance().removeFrameCallback(gamepadFrame)
        gamepadFrameAt = 0L
    }

    private val gamepadFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = ((frameTimeNanos - gamepadFrameAt) / 1_000_000f).coerceIn(0f, 50f)
            gamepadFrameAt = frameTimeNanos
            if (!gamepad.moving) {
                gamepadFrameAt = 0L
                return
            }
            gamepad.frame(dt)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Back from the Activity: closes the controller keyboard, a popup, a reset question or the editor. Returns false when there was none. */
    fun back(): Boolean {
        when {
            padKeyboardOpen -> closePadKeyboard()
            panelOpen -> if (panel?.back() != true) closePopup()
            popup != null -> closePopup()
            resetting -> { resetting = false; buildToolbar() }
            view.editing -> stopEditing()
            else -> return false
        }
        return true
    }

    /** Controller buttons from the Activity; keyboard keys only hide the touch controls and go on to the game. */
    fun onKey(e: KeyEvent): Boolean {
        val fromPad = e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)
        if (!fromPad && !KeyEvent.isGamepadButton(e.keyCode)) {
            if (isPhysicalKeyboard(e)) {
                padLast = false
                hardwareUsed()
            }
            return false
        }
        padLast = true
        padDevices += e.deviceId
        if (e.repeatCount > 0) return true
        hardwareUsed()
        // Signs, books and anvils give no sign that they take text, so the free right stick click opens the keyboard on a screen.
        if (!sink.grabbing && e.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR && gamepad.settings.menu(e.keyCode) == ControlKeys.NONE &&
            !CallbackBridge.gamepadDirect
        ) {
            when (e.action) {
                KeyEvent.ACTION_DOWN -> thumbROnScreen = !gamepad.holds(e.keyCode, e.deviceId)
                KeyEvent.ACTION_UP -> {
                    // Pressed in the world before a screen opened: let go of what it sent there instead.
                    if (gamepad.holds(e.keyCode, e.deviceId)) gamepad.button(e.keyCode, false, e.deviceId)
                    else if (thumbROnScreen) openPadKeyboard()
                    thumbROnScreen = false
                }
            }
            return true
        }
        if (CallbackBridge.gamepadDirect) return direct.button(e.keyCode, e.action == KeyEvent.ACTION_DOWN)
        return when (e.action) {
            KeyEvent.ACTION_DOWN -> gamepad.button(e.keyCode, true, e.deviceId)
            KeyEvent.ACTION_UP -> gamepad.button(e.keyCode, false, e.deviceId)
            else -> false
        }
    }

    private fun isPhysicalKeyboard(e: KeyEvent) = e.isFromSource(InputDevice.SOURCE_KEYBOARD) && !e.isSystem &&
        e.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && e.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0

    private fun mouse(e: MotionEvent): Boolean {
        if (view.editing || popup != null) return false
        hardwareUsed()
        val grabbing = sink.grabbing
        when (e.actionMasked) {
            MotionEvent.ACTION_SCROLL -> sink.scroll(e.getAxisValue(MotionEvent.AXIS_VSCROLL))
            else -> if (!grabbing) sink.cursorTo(e.x, e.y + view.yOffset)
        }
        mouseButtons(e.buttonState)
        if (grabbing && !hasPointerCapture() && hasWindowFocus()) {
            requestFocus()
            requestPointerCapture()
        }
        return true
    }

    private fun captured(e: MotionEvent): Boolean {
        noteMouseBack(e)
        if (paused) return true
        if (!sink.grabbing) {
            releasePointerCapture()
            return true
        }
        // A captured touchpad reports where each finger is, not how far it moved.
        if (e.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            touchpad.delta(e)?.let { (dx, dy) -> sink.cursorBy(dx * view.layout.lookSpeed, dy * view.layout.lookSpeed) }
            mouseButtons(e.buttonState)
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_SCROLL -> sink.scroll(e.getAxisValue(MotionEvent.AXIS_VSCROLL))
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                var dx = 0f
                var dy = 0f
                for (h in 0 until e.historySize) { dx += e.getHistoricalX(h); dy += e.getHistoricalY(h) }
                sink.cursorBy((dx + e.x) * view.layout.lookSpeed, (dy + e.y) * view.layout.lookSpeed)
            }
        }
        mouseButtons(e.buttonState)
        return true
    }

    /** Every mouse event the window gets passes here first, so a Back the back button makes can be told apart. */
    fun noteMouseBack(e: MotionEvent) {
        if (e.actionButton == MotionEvent.BUTTON_BACK &&
            (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || e.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE)
        ) {
            mouseBackAt = e.eventTime
        }
    }

    private fun mouseButtons(state: Int) {
        var now = 0
        if (state and MotionEvent.BUTTON_PRIMARY != 0) now = now or 1
        if (state and MotionEvent.BUTTON_SECONDARY != 0) now = now or 2
        if (state and MotionEvent.BUTTON_TERTIARY != 0) now = now or 4
        if (state and MotionEvent.BUTTON_BACK != 0) now = now or 8
        if (state and MotionEvent.BUTTON_FORWARD != 0) now = now or 16
        val changed = now xor mouseButtons
        mouseButtons = now
        for (b in 0..4) if (changed and (1 shl b) != 0) sink.mouse(b, now and (1 shl b) != 0)
    }

    // Small M3 building blocks

    private fun dp(v: Int) = (v * d).roundToInt()

    private fun str(id: Int) = context.getString(id)

    private fun percent(v: Float) = context.getString(R.string.percent, (v * 100).roundToInt())

    private fun switchRow(title: String, on: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val sw = M3Switch(context, colors).apply { checked = on }
        return row(title) {
            sw.checked = !sw.checked
            onChange(sw.checked)
        }.apply { addView(sw) }
    }

    private fun valueSlider(
        title: String,
        value: Float,
        min: Float,
        max: Float,
        format: (Float) -> String,
        snap: (Float) -> Float = { it },
        onChange: (Float) -> Unit,
    ) =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(16), dp(4))
            val shown = TextView(context).apply { textSize = 13f; typeface = mcFont; setTextColor(colors.onSurfaceVariant); text = format(value) }
            addView(LinearLayout(context).apply {
                addView(TextView(context).apply { text = title; textSize = 15f; typeface = mcFont; setTextColor(colors.onSurface) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(shown)
            })
            addView(seekBar(value, min, max) { raw -> val v = snap(raw); shown.text = format(v); onChange(v) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
        }

    private fun seekBar(
        value: Float,
        min: Float,
        max: Float,
        onStart: () -> Unit = {},
        onStop: () -> Unit = {},
        onChange: (Float) -> Unit,
    ) = object : SeekBar(context) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            return super.onTouchEvent(event)
        }
    }.apply {
        this.max = 100
        progress = ((value - min) / (max - min) * 100).roundToInt()
        progressTintList = ColorStateList.valueOf(colors.primary)
        thumbTintList = ColorStateList.valueOf(colors.primary)
        progressBackgroundTintList = ColorStateList.valueOf(colors.secondaryContainer)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(min + (max - min) * p / 100f)
            }
            override fun onStartTrackingTouch(s: SeekBar) { onStart() }
            override fun onStopTrackingTouch(s: SeekBar) { onStop() }
        })
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    /** Lets a controller reach [v] in a menu, with an outline while it has focus. */
    private fun focusable(v: View, radius: Float) {
        val c = colors
        v.isFocusable = true
        v.foreground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                cornerRadius = radius
                setStroke(dp(2), c.primary)
                setColor(withAlpha(c.onSurface, 0.08f))
            })
        }
    }

    private fun firstFocusable(v: View): View? {
        if (v.isFocusable && v.visibility == VISIBLE && v !is ScrollView) return v
        if (v !is ViewGroup) return null
        for (i in 0 until v.childCount) firstFocusable(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun ripple(base: Int, radius: Float) =
        RippleDrawable(ColorStateList.valueOf(withAlpha(colors.onSurface, 0.14f)), rounded(base, radius), rounded(0xFFFFFFFF.toInt(), radius))

    private fun card() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(colors.surfaceHigh, 28 * d)
        setPadding(0, dp(8), 0, dp(8))
        elevation = 0f
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text
        setTextColor(colors.onSurface)
        textSize = 13f
        typeface = mcFont
        setPadding(dp(8), 0, dp(8), 0)
    }

    private fun chip(text: String, filled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 13f
        typeface = mcFont
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(if (filled) colors.onPrimary else colors.onSurface)
        background = InsetDrawable(ripple(if (filled) colors.primary else 0, 20 * d), 0, dp(4), 0, dp(4))
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.38f
        focusable(this, 20 * d)
        setOnClickListener { if (isEnabled) onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
    }

    private fun toolbarToggle(): View {
        val glyph = if (toolbarHidden) ARROW_DOWN else ARROW_UP
        val size = dp(48)
        val paint = Paint().apply {
            isAntiAlias = false
            style = Paint.Style.FILL
            color = colors.onSurface
        }
        return object : View(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                glyph.draw(canvas, width / 2f, height / 2f, glyph.cell(20 * d), paint)
            }
        }.apply {
            val base = ripple(0, if (toolbarHidden) 24 * d else 20 * d)
            background = if (toolbarHidden) base else InsetDrawable(base, dp(4), dp(4), dp(4), dp(4))
            contentDescription = str(if (toolbarHidden) R.string.controls_toolbar_show else R.string.controls_toolbar_hide)
            setOnClickListener {
                toolbarHidden = !toolbarHidden
                buildToolbar()
            }
            layoutParams = ViewGroup.MarginLayoutParams(size, size).apply {
                if (!toolbarHidden) setMargins(dp(2), 0, dp(2), 0)
            }
        }
    }

    private fun addToolbarChip(text: String, filled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        val v = chip(text, filled, enabled, onClick)
        toolbarBar.addItem(v) { t ->
            v.textSize = 12f + t
            val hPad = ((6f + 6f * t) * d).roundToInt()
            v.setPadding(hPad, 0, hPad, 0)
            val g = (2f * t * d).roundToInt()
            (v.layoutParams as ViewGroup.MarginLayoutParams).setMargins(g, 0, g, 0)
        }
    }

    private fun addToolbarLabel(text: String) {
        val v = label(text)
        toolbarBar.addItem(v) { t ->
            v.textSize = 12f + t
            val hPad = ((4f + 4f * t) * d).roundToInt()
            v.setPadding(hPad, 0, hPad, 0)
        }
    }

    private fun addToolbarSlider(
        name: String,
        value: Float,
        min: Float,
        max: Float,
        onStart: () -> Unit = {},
        onStop: () -> Unit = {},
        onChange: (Float) -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
        }
        val lbl = label(name)
        val bar = seekBar(value, min, max, onStart = onStart, onStop = onStop, onChange = onChange)
        row.addView(lbl)
        row.addView(bar, LinearLayout.LayoutParams(dp(168), dp(48)))
        toolbarBar.addItem(row) { t ->
            lbl.textSize = 12f + t
            val hPad = ((4f + 4f * t) * d).roundToInt()
            lbl.setPadding(hPad, 0, hPad, 0)
            lbl.forceLayout()
            (bar.layoutParams as LinearLayout.LayoutParams).width = ((120f + 48f * t) * d).roundToInt()
            bar.forceLayout()
            val g = (2f * t * d).roundToInt()
            (row.layoutParams as ViewGroup.MarginLayoutParams).setMargins(g, 0, g, 0)
        }
    }

    private fun row(title: String, sub: String? = null, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(52)
        setPadding(dp(24), 0, dp(24), 0)
        background = ripple(0, 0f)
        focusable(this, 0f)
        addView(TextView(context).apply {
            text = title
            textSize = 15f
            typeface = mcFont
            setTextColor(colors.onSurface)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (sub != null) addView(TextView(context).apply {
            text = sub
            textSize = 13f
            typeface = mcFont
            setTextColor(colors.onSurfaceVariant)
            setPadding(dp(16), 0, 0, 0)
        })
        setOnClickListener { onClick() }
    }

    /** Fits toolbar items on one row by scaling them down, wrapping onto centered rows only past the floor. */
    private inner class FlowToolbar(context: android.content.Context) : ViewGroup(context) {
        private val rows = ArrayList<Row>()
        private val scalers = ArrayList<(Float) -> Unit>()
        private var fitWidth = -1
        private var fitScale: Float? = null

        private inner class Row(val width: Int, val height: Int, val views: List<View>)

        init {
            isClickable = true
        }

        fun addItem(view: View, scale: (Float) -> Unit = {}) {
            scalers += scale
            fitScale = null
            addView(view)
        }

        override fun removeAllViews() {
            scalers.clear()
            fitScale = null
            super.removeAllViews()
        }

        private fun applyScale(t: Float) {
            for (s in scalers) s(t)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            super.onTouchEvent(ev)
            return true
        }

        override fun generateDefaultLayoutParams() = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        override fun generateLayoutParams(attrs: android.util.AttributeSet?) = MarginLayoutParams(context, attrs)
        override fun generateLayoutParams(p: LayoutParams) = MarginLayoutParams(p)
        override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams

        private fun measureSingleRowWidth(t: Float): Int {
            applyScale(t)
            val unspecW = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val unspecH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var total = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val lp = child.layoutParams as MarginLayoutParams
                lp.resolveLayoutDirection(layoutDirection)
                val cwSpec = if (lp.width >= 0) MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) else unspecW
                val chSpec = if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else unspecH
                child.forceLayout()
                child.measure(cwSpec, chSpec)
                total += child.measuredWidth + lp.leftMargin + lp.rightMargin
            }
            return total
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthMode = MeasureSpec.getMode(widthMeasureSpec)
            val ownLp = layoutParams as? MarginLayoutParams
            val parentW = (parent as? View)?.width ?: 0
            // The spec can predate a margin change made during layout; the live margins bound it too.
            val roomW = if (parentW > 0 && ownLp != null) parentW - ownLp.leftMargin - ownLp.rightMargin else Int.MAX_VALUE
            val maxContentW = if (widthMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else max(0, minOf(MeasureSpec.getSize(widthMeasureSpec), roomW) - paddingLeft - paddingRight)

            // Probing resizes text and padding, which requests layout; reuse the fit for the same items and width.
            val cached = fitWidth == maxContentW && fitScale != null
            val scale = if (cached) fitScale!! else when {
                widthMode == MeasureSpec.UNSPECIFIED || childCount <= 1 -> 1f
                measureSingleRowWidth(1f) <= maxContentW -> 1f
                measureSingleRowWidth(0f) <= maxContentW -> {
                    var lo = 0f
                    var hi = 1f
                    repeat(8) {
                        val mid = (lo + hi) / 2f
                        if (measureSingleRowWidth(mid) <= maxContentW) lo = mid else hi = mid
                    }
                    lo
                }
                else -> 0f
            }
            fitWidth = maxContentW
            fitScale = scale
            applyScale(scale)

            val childWSpec = if (widthMode == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            } else {
                MeasureSpec.makeMeasureSpec(maxContentW, MeasureSpec.AT_MOST)
            }
            val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

            rows.clear()
            var curViews = ArrayList<View>()
            var rowW = 0
            var rowH = 0
            var maxRowW = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val lp = child.layoutParams as MarginLayoutParams
                lp.resolveLayoutDirection(layoutDirection)
                val cwSpec = if (lp.width >= 0) {
                    val capped = if (widthMode == MeasureSpec.UNSPECIFIED) lp.width else minOf(lp.width, maxContentW)
                    MeasureSpec.makeMeasureSpec(capped, MeasureSpec.EXACTLY)
                } else childWSpec
                val chSpec = if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else childHSpec
                child.forceLayout()
                child.measure(cwSpec, chSpec)
                val cw = child.measuredWidth + lp.leftMargin + lp.rightMargin
                val ch = child.measuredHeight + lp.topMargin + lp.bottomMargin
                if (curViews.isNotEmpty() && rowW + cw > maxContentW) {
                    rows += Row(rowW, rowH, curViews)
                    maxRowW = max(maxRowW, rowW)
                    curViews = ArrayList()
                    rowW = 0
                    rowH = 0
                }
                curViews += child
                rowW += cw
                rowH = max(rowH, ch)
            }
            if (curViews.isNotEmpty()) {
                rows += Row(rowW, rowH, curViews)
                maxRowW = max(maxRowW, rowW)
            }

            val totalW = paddingLeft + paddingRight + maxRowW
            val totalH = paddingTop + paddingBottom + rows.sumOf { it.height }
            val w = resolveSize(totalW, widthMeasureSpec)
            setMeasuredDimension(if (maxContentW == Int.MAX_VALUE) w else min(w, maxContentW + paddingLeft + paddingRight), resolveSize(totalH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = max(0, (r - l) - paddingLeft - paddingRight)
            var y = paddingTop
            for (row in rows) {
                var x = paddingLeft + max(0, (availW - row.width) / 2)
                for (child in row.views) {
                    val lp = child.layoutParams as MarginLayoutParams
                    lp.resolveLayoutDirection(layoutDirection)
                    val cw = child.measuredWidth + lp.leftMargin + lp.rightMargin
                    val ch = child.measuredHeight + lp.topMargin + lp.bottomMargin
                    val childLeft = x + lp.leftMargin
                    val childTop = y + (row.height - ch) / 2 + lp.topMargin
                    child.layout(childLeft, childTop, childLeft + child.measuredWidth, childTop + child.measuredHeight)
                    x += cw
                }
                y += row.height
            }
        }
    }

    companion object {
        private const val MAX_UNDO_STEPS = 50

        /** The bar folds up into its toggle, so the arrow points up to hide it and down to bring it back. */
        private val ARROW_UP = PixelGlyph(
            "....##....",
            "...####...",
            "..######..",
            ".###..###.",
            "###....###",
            "##......##",
        )
        private val ARROW_DOWN = PixelGlyph(
            "##......##",
            "###....###",
            ".###..###.",
            "..######..",
            "...####...",
            "....##....",
        )
        /** Layout files are a few KB; a larger pick is the wrong file and is not read into memory. */
        const val MAX_IMPORT_BYTES = 1 shl 20

        fun readCapped(input: java.io.InputStream): String = input.use {
            val bytes = it.readNBytesCompat(MAX_IMPORT_BYTES + 1)
            require(bytes.size <= MAX_IMPORT_BYTES) { "File is larger than $MAX_IMPORT_BYTES bytes" }
            bytes.toString(Charsets.UTF_8)
        }

        private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < limit) {
                val n = read(buf, 0, minOf(buf.size, limit - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private const val TAG = "PlControls"
        private const val PANEL_SHARE = 0.85f

        /**
         * What the open controller panel gets for [e]: A as the center key, which clicks the focused item, and null for
         * the other controller buttons. Unhandled, Android turns them into fallback keys: Y into Back, X and Start into
         * the center key.
         */
        fun forPanel(e: KeyEvent): KeyEvent? = when {
            e.keyCode == KeyEvent.KEYCODE_BUTTON_A -> KeyEvent(e.downTime, e.eventTime, e.action, KeyEvent.KEYCODE_DPAD_CENTER,
                e.repeatCount, e.metaState, e.deviceId, e.scanCode, e.flags, e.source)
            KeyEvent.isGamepadButton(e.keyCode) -> null
            else -> e
        }

        /** The last [lines] lines of a log file, reading at most its last 256 KB. */
        fun tail(file: File, lines: Int = 300): String {
            java.io.RandomAccessFile(file, "r").use { f ->
                val start = (f.length() - 256 * 1024).coerceAtLeast(0)
                f.seek(start)
                val bytes = ByteArray((f.length() - start).toInt())
                f.readFully(bytes)
                return String(bytes, Charsets.UTF_8).lines().takeLast(lines).joinToString("\n").trimEnd()
            }
        }
        const val REQUEST_IMPORT = 0x7c01
        const val REQUEST_EXPORT = 0x7c02

        val SHAPES = listOf(
            ButtonShape.SQUARE to R.string.controls_shape_square,
            ButtonShape.ROUNDED to R.string.controls_shape_rounded,
            ButtonShape.CIRCLE to R.string.controls_shape_circle,
        )

        fun actionName(a: ControlKeys.Action): Int = when (a) {
            ControlKeys.Action.JUMP -> R.string.controls_action_jump
            ControlKeys.Action.SNEAK -> R.string.controls_action_sneak
            ControlKeys.Action.SPRINT -> R.string.controls_action_sprint
            ControlKeys.Action.INVENTORY -> R.string.controls_action_inventory
            ControlKeys.Action.CHAT -> R.string.controls_action_chat
            ControlKeys.Action.PAUSE -> R.string.controls_action_pause
            ControlKeys.Action.DROP -> R.string.controls_action_drop
            ControlKeys.Action.CAMERA -> R.string.controls_action_camera
            ControlKeys.Action.KEYBOARD -> R.string.controls_action_keyboard
            ControlKeys.Action.CONTROLS -> R.string.controls_action_controls
            ControlKeys.Action.ATTACK -> R.string.controls_action_attack
            ControlKeys.Action.USE -> R.string.controls_action_use
            ControlKeys.Action.PICK_BLOCK -> R.string.controls_action_pick_block
            ControlKeys.Action.SWAP_HANDS -> R.string.controls_action_swap_hands
            ControlKeys.Action.PLAYER_LIST -> R.string.controls_action_player_list
            ControlKeys.Action.COMMAND -> R.string.controls_action_command
            ControlKeys.Action.SCREENSHOT -> R.string.controls_action_screenshot
            ControlKeys.Action.HIDE_HUD -> R.string.controls_action_hide_hud
            ControlKeys.Action.DEBUG -> R.string.controls_action_debug
            ControlKeys.Action.ADVANCEMENTS -> R.string.controls_action_advancements
            ControlKeys.Action.SCROLL_UP -> R.string.controls_action_scroll_up
            ControlKeys.Action.SCROLL_DOWN -> R.string.controls_action_scroll_down
            ControlKeys.Action.HIDE_CONTROLS -> R.string.controls_action_hide_controls
            ControlKeys.Action.VIRTUAL_MOUSE -> R.string.controls_action_virtual_mouse
            ControlKeys.Action.MOUSE_BACK -> R.string.controls_action_mouse_back
            ControlKeys.Action.MOUSE_FORWARD -> R.string.controls_action_mouse_forward
        }
    }
}
