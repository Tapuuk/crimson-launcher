package com.phonelauncher.engine

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.controls.DefaultLayout
import com.phonelauncher.engine.frames.NativeFrameTimeSource
import com.phonelauncher.engine.game.GameActivity
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameLaunchSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import java.io.File

/**
 * Drives a game whose window goes through SDL's one Android window: checks every SDL window it opened was that one,
 * sends it home and back, changes its resolution from the in-game menu, and checks it keeps drawing throughout.
 */
internal class SdlWindowDriver(private val ctx: Context, private val paths: TestPaths) {
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    /**
     * [minWindows] is how many SDL windows the game opens; [renderer] decides which engine hooks SDL must report.
     * [putsContextsAside] is false for a game that binds one context, which then must never lose the window. [settle] runs
     * after the window checks and before the game is sent home. [knownStop] names a known reason, from the game log and the
     * game process's engine and Mesa log lines, for a
     * game that stops drawing on this device; the checks after the window count are then skipped with it.
     */
    suspend fun check(handle: GameHandle, renderer: RendererId, minWindows: Int, putsContextsAside: Boolean, settle: suspend () -> Unit = {}, knownStop: (String) -> String? = { null }) {
        val pid = processPid(ctx, ":game") ?: error("no game process")
        val started = steadyFrames(handle, "start")
        val seen = LinkedHashSet<String>()
        val windows = windowLog(pid, seen).mapNotNull { WINDOW.find(it)?.groupValues?.get(1) }
        Log.i(TAG, "SDL windows: $windows")
        val hooks = "SDL integration enabled, hooks 0x" + (if (renderer == RendererId.ZINK) ZINK_HOOKS else GLES_HOOKS).toString(16)
        assertTrue("no \"$hooks\" line", windowLog(pid).any { hooks in it })
        if (!putsContextsAside) assertEquals("contexts put aside", emptyList<String>(), windowLog(pid).filter { ASIDE in it })
        assertTrue("${windows.size} SDL windows, expected at least $minWindows", windows.size >= minWindows)
        assertEquals("SDL windows were not all the one window: $windows", 1, windows.toSet().size)
        assertTrue("a window was null: $windows", windows.none { it == "0x0" || it == "(nil)" })
        if (!started) knownStop(gameLog(handle) + windowLog(pid).joinToString("\n"))?.let { assumeFalse(it, true) }
        assertTrue("no steady frames after the first", started)
        settle()

        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        delay(PAUSE_MS)
        assertTrue("the game stopped while paused: ${handle.state.value}", handle.state.value is GameState.Running)
        handle.frames.drain(LongArray(4096))
        showGame()
        assertTrue("no frames after resume", steadyFrames(handle, "resume"))
        windowLog(pid, seen)

        // The system closes a background Activity under memory pressure; the game keeps running and a new window reattaches.
        val tasks = ctx.getSystemService(ActivityManager::class.java).appTasks.filter { task ->
            runCatching { task.taskInfo?.baseActivity?.className == GameActivity::class.java.name }.getOrDefault(false)
        }
        assertEquals("game tasks", 1, tasks.size)
        tasks.single().finishAndRemoveTask()
        delay(PAUSE_MS)
        assertTrue("the game stopped with its window closed: ${handle.state.value}", handle.state.value is GameState.Running)
        handle.frames.drain(LongArray(4096))
        showGame()
        delay(2_000)
        windowLog(pid, seen)
        assertTrue("no frames in the recreated window", steadyFrames(handle, "recreate"))
        windowLog(pid, seen)

        val before = resolutionRow()
        setResolution(RESOLUTION_PROGRESS)
        delay(2_000)
        val after = resolutionRow()
        Log.i(TAG, "resolution $before -> $after")
        assertTrue("the resolution did not change: $before -> $after", before != after)
        assertTrue("no frames after the resolution change", steadyFrames(handle, "resolution"))
        assertTrue("the game stopped: ${handle.state.value}", handle.state.value is GameState.Running)

        windowLog(pid, seen)
        val log = seen.toList()
        log.forEach { Log.i(TAG, "game: $it") }
        val after2 = log.mapNotNull { WINDOW.find(it)?.groupValues?.get(1) }
        assertEquals("a window was opened again after start: $after2", windows, after2)
        val surfaces = log.count { "Window surface" in it && "game running true" in it }
        Log.i(TAG, "window surfaces handed to the running game: $surfaces")
        assertTrue("the running game never got a new window surface", surfaces >= 1)
    }

    private fun showGame() = ctx.startActivity(
        Intent().setClassName(ctx, GameActivity::class.java.name)
            .putExtra(GameActivity.EXTRA_CHANNEL_DIR, channelDir().path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    private fun gameLog(handle: GameHandle): String =
        File(handle.gameDir, "logs/latest.log").takeIf { it.isFile }?.readText().orEmpty()

    /**
     * Waits up to [STEADY_TIMEOUT_MS] for [MIN_FRAMES] frames within one [WINDOW_MS]; a slow emulator pauses while it
     * loads. A frame counts once the game swapped it and the window on screen received it: a swap into a window that
     * is gone can still succeed.
     */
    private suspend fun steadyFrames(handle: GameHandle, step: String): Boolean = NativeFrameTimeSource.open(GameChannel(channelDir()).ring).use { ring ->
        val buf = LongArray(4096)
        val deadline = System.currentTimeMillis() + STEADY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && handle.state.value is GameState.Running) {
            var swapped = 0
            val shownBefore = ring.surfaceFrames()
            val end = System.currentTimeMillis() + WINDOW_MS
            while (System.currentTimeMillis() < end) {
                swapped += handle.frames.drain(buf)
                delay(250)
            }
            val shown = ring.surfaceFrames() - shownBefore
            Log.i(TAG, "$step: $swapped frames swapped, $shown shown in ${WINDOW_MS / 1000} s")
            if (swapped >= MIN_FRAMES && shown >= MIN_FRAMES) return@use true
        }
        false
    }

    private fun channelDir(): File = File(paths.cacheDir, "engine-launch").walkTopDown()
        .filter { it.name == GameLaunchSpec.CLAIMED_FILE_NAME }
        .maxBy { it.lastModified() }.parentFile!!

    /** The text of the controls menu's Resolution row, opening the menu first. */
    private suspend fun resolutionRow(): String {
        openControlsMenu()
        val row = waitForText(ctx.getString(R.string.menu_resolution))
        val parent = row.parent
        val text = (0 until parent.childCount).mapNotNull { parent.getChild(it)?.text?.toString() }.joinToString(" ")
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        delay(500)
        return text
    }

    /** Opens Resolution in the controls menu and moves its slider to [progress] of 100, as a player's drag does. */
    private suspend fun setResolution(progress: Int) {
        openControlsMenu()
        val row = waitForText(ctx.getString(R.string.menu_resolution))
        assertTrue("could not open Resolution", clickable(row).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val slider = withTimeout(10_000) {
            var found: AccessibilityNodeInfo? = null
            while (found == null) { found = find(ui.rootInActiveWindow) { it.className == "android.widget.SeekBar" }; if (found == null) delay(200) }
            found
        }
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress.toFloat()) }
        assertTrue("the slider refused the progress", slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
        delay(1_500)
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        delay(500)
    }

    /** Taps the controls button where the default layout puts it in the game's menus, where these checks run. */
    private suspend fun openControlsMenu() {
        val window = Rect()
        withTimeout(10_000) {
            while (ui.rootInActiveWindow?.packageName != ctx.packageName) delay(200)
        }
        ui.rootInActiveWindow.getBoundsInScreen(window)
        val d = ctx.resources.displayMetrics.density
        val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).cutout else null
        val left = (cutout?.safeInsetLeft ?: 0).toFloat()
        val top = (cutout?.safeInsetTop ?: 0).toFloat()
        val w = window.width() - left - (cutout?.safeInsetRight ?: 0)
        val h = window.height() - top
        val layout = DefaultLayout.layout
        val fit = layout.fitScale(1f, w / d, h / d)
        val b = layout.menuButton(inGame = false)!!.let { it.copy(x = it.x * fit, y = it.y * fit, width = it.width * fit, height = it.height * fit) }
        val x = window.left + left + b.left(w, d) + b.width * d / 2
        val y = window.top + top + b.top(h, d) + b.height * d / 2
        Log.i(TAG, "tapping the controls button at $x,$y in $window, fit $fit")
        ui.executeShellCommand("input tap ${x.toInt()} ${y.toInt()}").close()
    }

    private suspend fun waitForText(text: String): AccessibilityNodeInfo = withTimeout(10_000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            found = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull { it.text?.toString() == text }
            if (found == null) delay(200)
        }
        found
    }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        return n ?: node
    }

    private fun find(node: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (match(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), match)?.let { return it }
        return null
    }

    /**
     * The game process's own PLHook and PlGame lines from logcat, also added to [seen]: a GL driver that floods logcat
     * pushes the early lines out of its buffer before the end of a check.
     */
    private fun windowLog(pid: Int, seen: MutableSet<String>? = null): List<String> {
        val pfd = ui.executeShellCommand("logcat -d --pid=$pid -s PLHook:I PlGame:I MESA:W")
        val lines = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readLines()
        seen?.addAll(lines)
        return lines
    }

    private companion object {
        const val TAG = "SdlWindowDriver"
        const val STEADY_TIMEOUT_MS = 3 * 60_000L
        const val WINDOW_MS = 10_000L
        /** 1.7.10's main menu draws about one frame a second on the API 26 emulator; a window that shows nothing gets 0. */
        const val MIN_FRAMES = 5
        const val PAUSE_MS = 8_000L
        const val RESOLUTION_PROGRESS = 40
        const val GLES_HOOKS = 0x3
        const val ZINK_HOOKS = 0x1f
        const val ASIDE = "beside the window's"
        val WINDOW = Regex("""SDL_CreateWindow ".*" -> (\S+) \(\d+ open\)""")
    }
}
