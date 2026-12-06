package com.phonelauncher.engine.game

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.os.SystemClock
import android.os.Process
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.util.Log
import com.phonelauncher.engine.controls.GameControls
import com.phonelauncher.engine.controls.GameWindow
import com.phonelauncher.engine.controls.MouseBack
import androidx.core.view.ViewCompat
import com.phonelauncher.engine.launch.GameChannel
import dagger.hilt.android.EntryPointAccessors
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.phonelauncher.engine.frames.PlHookNative
import com.phonelauncher.engine.frames.VulkanGate
import com.phonelauncher.engine.frames.RingLiveStats
import com.phonelauncher.engine.launch.GameLaunchSpec
import net.kdt.pojavlaunch.EfficientAndroidLWJGLKeycode
import net.kdt.pojavlaunch.LwjglGlfwKeycode
import net.kdt.pojavlaunch.utils.JREUtils
import org.libsdl.app.SDL
import org.libsdl.app.SDLActivity
import org.libsdl.app.SDLSurface
import org.lwjgl.glfw.CallbackBridge
import java.io.File

/**
 * The game's window, in the `:game` process. Draws into a TextureView whose surface becomes the engine's
 * bridge window; every texture update also feeds the frame ring as a fallback frame source.
 * Touch, mouse and controller input go through [GameControls]; hardware keys are sent here.
 * A launch starts only by claiming its channel's spec, so saved state never replays one. When the Activity is
 * recreated inside a process whose game is still running, the new one shows that game in a fresh window.
 */
class GameActivity : Activity(), TextureView.SurfaceTextureListener, GameWindow {
    private var game: RunningGame? = null
    private var controls: FrameLayout? = null
    private var keyboardCheck: Runnable? = null
    private var overlay: GameOverlay.Handle? = null
    private var backCallback: OnBackInvokedCallback? = null
    private val doubleBack = DoubleBack()
    private val handler = Handler(Looper.getMainLooper())
    private val sendEsc = Runnable { CallbackBridge.sendKeyPress(LwjglGlfwKeycode.GLFW_KEY_ESCAPE.toInt()) }
    private var input: GameControls? = null
    private var surfaceLayer: ScaledSurfaceLayer? = null
    private var texture: TextureView? = null
    /** This window's surface exists. Without it the gate stays shut, so an acquire never runs against a gone window. */
    private var surfaceReady = false
    private val spec: GameLaunchSpec? get() = game?.spec
    private var audioFocus: AudioFocusRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        val channel = intent.getStringExtra(EXTRA_CHANNEL_DIR)
        // A recreated Activity (after process death) may carry its old launch's Intent or a new one. Only a spec
        // nobody has claimed yet starts a game, so an old launch is never replayed and a new one is not lost.
        if (channel == null) {
            finishAndRemoveTask()
            return
        }
        running?.let { live ->
            if (live.channel == channel) {
                Log.i(TAG, "Reattaching the window to the running game $channel")
                show(live)
            } else {
                GameRunner.writeLaunchFailure(GameChannel(File(channel)), "Another game is still running in the game process")
                finish()
            }
            return
        }
        val s = runCatching { GameLaunchSpec.claim(File(channel)) }.getOrElse {
            GameRunner.writeLaunchFailure(GameChannel(File(channel)), "Could not read the launch spec: $it")
            finishAndRemoveTask()
            Runtime.getRuntime().halt(1)
            return
        }
        if (s == null) {
            Log.w(TAG, "Not restarting launch $channel: it was already started or cleaned up (saved state: ${savedInstanceState != null})")
            finishAndRemoveTask()
            return
        }
        val token = GameService.PendingTokens.take(channel) ?: run {
            GameRunner.writeLaunchFailure(GameChannel(File(channel)), "The access token did not reach the game process")
            finishAndRemoveTask()
            Runtime.getRuntime().halt(1)
            return
        }
        GameClipboard.init(this)
        CallbackBridge.scaleFactor = s.scaleFactor
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        startForegroundService(Intent(this, GameService::class.java).setAction(GameService.ACTION_FOREGROUND))
        val live = RunningGame(channel, s)
        live.runner = GameRunner(application, s, token)
        running = live
        show(live)
    }

    private fun show(live: RunningGame) {
        game = live
        live.activity = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        val layer = ScaledSurfaceLayer(this).also {
            it.scale = live.scale
            it.textureView.surfaceTextureListener = this
            it.onWindowSizeChanged = ::notifyWindowSize
            surfaceLayer = it
            texture = it.textureView
        }
        CallbackBridge.scaleFactor = live.scale
        input = GameControls(this, File(live.spec.gameDir), live.scale, this, startLayout = live.spec.controlsLayout, instanceId = live.spec.instanceId)
            .also(layer::addView)
        input?.controllerPanel = runCatching {
            EntryPointAccessors.fromApplication(application, GameProcessEntryPoint::class.java).controllerPanel().orElse(null)
        }.getOrNull()
        input?.padTextKeyboard = runCatching {
            EntryPointAccessors.fromApplication(application, GameProcessEntryPoint::class.java).padTextKeyboard().orElse(null)
        }.getOrNull()
        controls = layer
        // With predictive back on (Android 13+), Back never arrives as a key event and would finish the window.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { back() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        // The picture slides up above the soft keyboard so the chat line stays in sight; touches move with it.
        ViewCompat.setOnApplyWindowInsetsListener(layer) { v, insets ->
            slideAboveKeyboard(v, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
            insets
        }
        setContentView(layer)
        PhoneDisplay.apply(this, live.spec.display, layer)
        attachOverlay(live)
    }

    /** The JVM cannot be restarted in this process, so a second launch request is refused. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val channel = intent.getStringExtra(EXTRA_CHANNEL_DIR) ?: return
        if (channel != game?.channel) {
            GameRunner.writeLaunchFailure(GameChannel(File(channel)), "Another game is still running in the game process")
        }
    }

    private fun attachOverlay(live: RunningGame) {
        val parent = controls ?: return
        if (isFinishing || isDestroyed || overlay != null) return
        val bound = runCatching {
            EntryPointAccessors.fromApplication(application, GameProcessEntryPoint::class.java).gameOverlay().orElse(null)
        }.getOrNull() ?: return
        val stats = RingLiveStats.flow(GameChannel(File(live.channel)).ring)
        overlay = runCatching { bound.attach(parent, stats) }.onFailure { Log.e(TAG, "The game overlay failed to attach", it) }.getOrNull()
        input?.monitor = overlay
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
        backCallback = null
        handler.removeCallbacks(sendEsc)
        overlay?.let { runCatching { it.close() } }
        overlay = null
        audioFocus?.let { r -> runCatching { getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(r) } }
        audioFocus = null
        surfaceLayer = null
        texture = null
        game?.let {
            if (it.activity === this) {
                it.activity = null
                // A finished window never comes back, so a render thread waiting for it would wait forever.
                if (isFinishing) VulkanGate.shutdown()
            }
        }
        super.onDestroy()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val live = game ?: return
        val scale = live.scale
        surfaceLayer?.scale = scale
        val (w, h) = surfaceLayer?.applyReportedSize(surface, width, height) ?: (friendly(width, scale) to friendly(height, scale))
        CallbackBridge.physicalWidth = width
        CallbackBridge.physicalHeight = height
        CallbackBridge.windowWidth = w
        CallbackBridge.windowHeight = h
        Log.i(TAG, "Window surface ${width}x$height, game ${w}x$h, game running ${live.jvmStarted}")
        val window = Surface(surface)
        val reattachSdl = live.jvmStarted && SDL.enabled
        // Stale before the gate opens and the new window in place before it does, so the acquire that wakes up
        // recreates the swapchain against this window.
        if (live.jvmStarted) PlHookNative.nativeMarkSwapchainStale()
        if (reattachSdl) releaseSdlWindow()
        attachSdl(window)
        surfaceReady = true
        if (live.jvmStarted) {
            JREUtils.setupBridgeWindow(window)
            CallbackBridge.sendUpdateWindowSize(w, h)
            if (SDL.enabled) SDLActivity.getSDLSurface()?.let { it.surfaceChanged(it.holder, PixelFormat.RGBA_8888, w, h) }
            if (reattachSdl) SDLActivity.nativeResume()
            openGate()
            return
        }
        openGate()
        live.jvmStarted = true
        live.runner?.start(window, w, h)
    }

    /**
     * SDL keeps drawing into the old window's EGL surface until that surface is freed, and frees it only once the
     * game's thread has put its context down at an event pump. The pause lasts until the new window is attached, when
     * SDL makes the context current on the new surface.
     */
    private fun releaseSdlWindow() {
        SDLActivity.nativePause()
        SDLActivity.getSDLSurface()?.let { it.surfaceDestroyed(it.holder) }
    }

    /** Gives SDL this window. SDL's own Activity is not used; games that open SDL draw into the same surface. */
    private fun attachSdl(window: Surface) {
        SDL.initialize()
        SDL.setContext(this)
        SDLActivity.externalInitialize(SDLSurface(this), controls, window)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val scale = game?.scale ?: 1f
        surfaceLayer?.scale = scale
        val (w, h) = surfaceLayer?.applyReportedSize(surface, width, height) ?: (friendly(width, scale) to friendly(height, scale))
        notifyWindowSize(width, height, w, h)
    }

    private fun notifyWindowSize(physicalW: Int, physicalH: Int, w: Int, h: Int) {
        CallbackBridge.physicalWidth = physicalW
        CallbackBridge.physicalHeight = physicalH
        CallbackBridge.windowWidth = w
        CallbackBridge.windowHeight = h
        CallbackBridge.sendUpdateWindowSize(w, h)
        if (SDL.enabled) SDLActivity.getSDLSurface()?.let { it.surfaceChanged(it.holder, PixelFormat.RGBA_8888, w, h) }
    }

    override val logFile: File? get() = spec?.let { File(it.sessionDir, "latestlog.txt") }

    override val resolution: Float get() = game?.scale ?: 1f

    /** Changes the game's resolution for the rest of this session; the launch setting stays as it is. */
    override fun setResolution(scale: Float) {
        val live = game ?: return
        live.scale = scale.coerceIn(0.25f, 1f)
        CallbackBridge.scaleFactor = live.scale
        input?.setWindowScale(live.scale)
        surfaceLayer?.scale = live.scale
        surfaceLayer?.syncBufferSize(notifyGameIfChanged = true)
    }

    /** Stops the game as the launcher's Stop does, and tells the launcher it was the player's choice. */
    override fun quit() {
        if (game != null) stopRunningGame("menu")
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        surfaceReady = false
        val live = game
        if (live != null && live.activity === this && live.jvmStarted && !isChangingConfigurations) {
            PlHookNative.nativeMarkSwapchainStale()
            VulkanGate.setForeground(false)
        }
        return false
    }

    /** Opens the Vulkan gate only once this window has a surface; until then a stop's close stays in place. */
    private fun openGate() {
        if (surfaceReady) VulkanGate.setForeground(true)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        PlHookNative.nativeSurfaceFrame(System.nanoTime())
        surfaceLayer?.onFramePresented()
    }

    // With the controller panel or the side menu open, an unused stick or hat event becomes D-pad keys in the window, which move focus there.
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        input?.noteMouseBack(event)
        return routeGenericMotion(event)
    }

    private fun routeGenericMotion(event: MotionEvent): Boolean = when {
        input?.panelOpen == true -> super.dispatchGenericMotionEvent(event)
        // The stick's move is left unhandled on purpose, so it comes back as D-pad keys that move the keyboard's selection.
        input?.padKeyboardMotion(event) == true -> super.dispatchGenericMotionEvent(event)
        input?.paused == true -> super.dispatchGenericMotionEvent(event)
        else -> input?.onGeneric(event) == true || super.dispatchGenericMotionEvent(event)
    }

    // Before Android 11 the bars stay shown after another app or a picker covered the game.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (SDL.enabled) SDLActivity.nativeFocusChanged(hasFocus)
        setWindowAttrib(LwjglGlfwKeycode.GLFW_FOCUSED, hasFocus)
        if (hasFocus) {
            openGate()
            hideSystemBars()
            surfaceLayer?.scheduleResync()
        }
    }

    /**
     * Before Android 11 the insets are not dispatched again when the keyboard hides, so the picture would stay up and
     * the system bars the keyboard brought stay shown. While it is up, the window's visible frame says when it is gone.
     */
    private fun slideAboveKeyboard(layer: View, keyboard: Int) {
        val k = keyboard.coerceAtLeast(0)
        texture?.translationY = -k.toFloat()
        input?.let { ctrl ->
            ctrl.setKeyboardOffset(k)
            (ctrl.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                if (lp.bottomMargin != k) {
                    lp.bottomMargin = k
                    ctrl.layoutParams = lp
                }
            }
        }
        keyboardCheck?.let(layer::removeCallbacks)
        keyboardCheck = null
        if (k == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        val check = Runnable {
            val frame = Rect().also(layer::getWindowVisibleDisplayFrame)
            val now = (layer.rootView.height - frame.bottom).coerceAtLeast(0)
            if (now == 0) hideSystemBars()
            slideAboveKeyboard(layer, now)
        }
        keyboardCheck = check
        layer.postDelayed(check, KEYBOARD_RECHECK_MS)
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (input?.onActivityResult(requestCode, resultCode, data) != true) super.onActivityResult(requestCode, resultCode, data)
    }

    /** In a world, leaving the window opens the game's pause screen, as on a desktop that loses focus. */
    override fun onPause() {
        input?.release()
        handler.removeCallbacks(sendEsc)
        if (game?.jvmStarted == true && CallbackBridge.isGrabbing()) CallbackBridge.sendKeyPress(LwjglGlfwKeycode.GLFW_KEY_ESCAPE.toInt())
        setWindowAttrib(LwjglGlfwKeycode.GLFW_FOCUSED, false)
        setWindowAttrib(LwjglGlfwKeycode.GLFW_HOVERED, false)
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        setWindowAttrib(LwjglGlfwKeycode.GLFW_VISIBLE, true)
        openGate()
        surfaceLayer?.scheduleResync()
    }

    override fun onResume() {
        super.onResume()
        openGate()
        hideSystemBars()
        surfaceLayer?.scheduleResync()
        input?.resume()
        setWindowAttrib(LwjglGlfwKeycode.GLFW_FOCUSED, true)
        setWindowAttrib(LwjglGlfwKeycode.GLFW_HOVERED, true)
        takeAudioFocus()
    }

    /** The game only reads these while its window is shown; before that the bridge drops them. */
    private fun setWindowAttrib(attrib: Int, on: Boolean) {
        if (game?.jvmStarted != true) return
        runCatching { CallbackBridge.nativeSetWindowAttrib(attrib, if (on) 1 else 0) }
    }

    /** Other apps pause or duck their audio while the game is in front; when one takes the audio back, a world pauses. */
    private fun takeAudioFocus() {
        val am = getSystemService(AudioManager::class.java) ?: return
        val request = audioFocus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS && game?.jvmStarted == true && CallbackBridge.isGrabbing()) {
                    CallbackBridge.sendKeyPress(LwjglGlfwKeycode.GLFW_KEY_ESCAPE.toInt())
                }
            }, handler)
            .build()
            .also { audioFocus = it }
        runCatching { am.requestAudioFocus(request) }
    }

    /** Only the window the game draws into closes the gate: a replaced Activity stopping later must not shut the new one's. */
    override fun onStop() {
        setWindowAttrib(LwjglGlfwKeycode.GLFW_VISIBLE, false)
        surfaceLayer?.markStale()
        if (!isChangingConfigurations && game?.activity === this) VulkanGate.setForeground(false)
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideSystemBars()
        surfaceLayer?.scheduleResync()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        surfaceLayer?.markStale()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val controls = input
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && !MouseBack.isMouseKey(event)) back()
            return true
        }
        // Select with Start toggles the panel even while the controller keyboard is open.
        if (controls?.panelKey(event) == true) return true
        if (controls?.padKeyboardKey(event) == true) return true
        if (controls?.panelOpen == true) return GameControls.forPanel(event)?.let { super.dispatchKeyEvent(it) } ?: true
        if (controls?.paused == true) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) controls.back()
                return true
            }
            return GameControls.forPanel(event)?.let { super.dispatchKeyEvent(it) } ?: true
        }
        if (input?.onKey(event) == true) return true
        val index = EfficientAndroidLWJGLKeycode.getIndexByKey(event.keyCode)
        if (EfficientAndroidLWJGLKeycode.containsIndex(index) && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            EfficientAndroidLWJGLKeycode.execKey(event, index)
            controls?.keyboardKeySent(EfficientAndroidLWJGLKeycode.getValueByIndex(index).toInt(), event.action == KeyEvent.ACTION_DOWN)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Back closes the controls menu or editor; two within 400 ms open the side menu; otherwise it is Esc in the
     * game. In a world with no screen open (the mouse is grabbed) Esc waits out the 400 ms, so a double back
     * never opens the game's pause screen under the menu. On the game's own screens Esc is instant.
     */
    private fun back() {
        val controls = input
        if (controls?.mouseBackJustUsed(SystemClock.uptimeMillis()) == true) return
        if (controls?.back() == true) return
        if (doubleBack.onBack(SystemClock.uptimeMillis()) && controls != null) {
            handler.removeCallbacks(sendEsc)
            controls.showSideMenu()
        } else if (CallbackBridge.isGrabbing()) {
            handler.postDelayed(sendEsc, DoubleBack.WINDOW_MS)
        } else {
            CallbackBridge.sendKeyPress(LwjglGlfwKeycode.GLFW_KEY_ESCAPE.toInt())
        }
    }

    /** The one game this process runs. A recreated Activity shows it again instead of starting another. */
    private class RunningGame(val channel: String, val spec: GameLaunchSpec) {
        @Volatile var scale: Float = spec.scaleFactor
        @Volatile var runner: GameRunner? = null
        @Volatile var jvmStarted = false
        @Volatile var activity: GameActivity? = null
    }

    companion object {
        const val EXTRA_CHANNEL_DIR = "com.phonelauncher.engine.CHANNEL_DIR"
        private const val TAG = "PlGame"
        private const val KEYBOARD_RECHECK_MS = 250L

        /** Set on the main thread once a launch is claimed; the JVM runs once per process. */
        @Volatile private var running: RunningGame? = null

        /**
         * Stops the running game as the in-game Quit does: the launcher reads the stop request and treats the exit as
         * the player's choice. Swiping the game away in Recents comes here too.
         */
        internal fun stopRunningGame(reason: String) {
            val live = running ?: return
            runCatching { GameChannel(File(live.channel)).stopRequest.writeText(reason) }
            Process.killProcess(Process.myPid())
        }

        /** Scaled size rounded down to an even number, as the engine's surface expects. */
        fun friendly(px: Int, scale: Float): Int {
            val v = (px * scale).toInt()
            return (if (v % 2 != 0) v - 1 else v).coerceAtLeast(2)
        }
    }
}
