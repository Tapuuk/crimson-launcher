package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LiveFrameStats
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.engine.frames.RingLiveStats
import com.phonelauncher.engine.launch.GameChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: installs through the app's install work and plays through Play's [com.phonelauncher.app.launch.LaunchController]
 * with the real engine, as an offline player. Needs `-e liveNetwork true`. An installed instance with the same name is
 * reused, so only the first run downloads and runs the loader installer.
 */
@RunWith(AndroidJUnit4::class)
class PlayLiveTest {
    private val live = LivePlay()
    private val context: Context = live.context
    private val graph = live.graph
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun forge1201() = playsToTheTitleScreen("Forge 1.20.1 live", "1.20.1", Loader.FORGE)

    @Test fun neoForge1211() = playsToTheTitleScreen("NeoForge 1.21.1 live", "1.21.1", Loader.NEOFORGE)

    @Test fun vanilla1214() = playsToTheTitleScreen("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)

    /** Minecraft's own Vulkan backend; on a device without its extensions the game falls back to OpenGL. */
    @Test fun nativeVulkan262() = playsToTheTitleScreen("26.2 live", "26.2", Loader.VANILLA, RendererId.NATIVE_VULKAN)

    /** The FPS overlay over the running game, against the frame times the session wrote. */
    @Test fun fpsOverlayOverTheGame() = runBlocking {
        graph.settings().update { it.copy(fpsOverlay = true) }
        try {
            val instance = live.installed("Fabric 1.21.4 live", "1.21.4", Loader.FABRIC)
            val shotAt = live.play(instance, "fps-overlay-fabric-1214")
            assertOverlayOverTheGame()
            val session = live.stop(instance)
            val frames = graph.sessions().frames(File(session.dirPath))
            val stats = graph.sessions().stats(File(session.dirPath))
            val lastSecond = frames.count { it in shotAt - 1_000_000_000L..shotAt }
            val beforeShot = frames.filter { it <= shotAt }.takeLast(LiveFrameStats.WINDOW + 1).toLongArray()
            val atShot = RingLiveStats.stats(beforeShot, beforeShot.size, shotAt)
            Log.i(TAG, "frames.bin at the screenshot: ${"%.1f".format(atShot.fps)} FPS, $lastSecond frames in the second before it, " +
                "newest frame times ${atShot.recentFrameMs.takeLast(10).joinToString { "%.0f".format(it) }} ms; session stats $stats")
            assertTrue("no frames around the screenshot", lastSecond > 0)
            assertTrue("stats counted ${stats.frameCount} of ${frames.size} frames", stats.frameCount > 0)
        } finally {
            graph.settings().update { it.copy(fpsOverlay = false) }
        }
    }

    /**
     * The FPS overlay and the touch controls over the game together: both are in GameActivity's view tree, and a tap
     * through the controls still reaches the game, which quits when the title screen's Quit Game button is tapped.
     */
    @Test fun touchAndFpsOverlayTogether() = runBlocking<Unit> {
        graph.settings().update { it.copy(fpsOverlay = true) }
        try {
            val instance = live.installed("1.16.5 live", "1.16.5", Loader.VANILLA)
            live.play(instance, "touch-and-fps-overlay")
            assertOverlayOverTheGame()
            val tree = gameViewTree()
            val controls = Regex("""GameControls\{[0-9a-f]+ (\S+) \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)""").find(tree)
            Log.i(TAG, "controls in GameActivity: ${controls?.value}")
            assertTrue("no GameControls in GameActivity's view tree", controls != null)
            assertEquals("controls visibility in ${controls!!.value}", 'V', controls.groupValues[1][0])

            val options = File(graph.paths().gameDir(instance.id), "options.txt").readLines()
            fun option(key: String) = options.first { it.startsWith("$key:") }.substringAfter(':').toInt()
            val (x, y) = quitButton(option("overrideWidth"), option("overrideHeight"))
            val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
            Log.i(TAG, "tapping Quit Game at $x,$y")
            shell("input tap $x $y")
            withTimeout(30_000) { while ("Stopping!" !in log.readText()) delay(500) }
            Log.i(TAG, "the game quit from the tap")
            withTimeout(60_000) { graph.launcher().state.first { it !is LaunchState.Playing } }
            live.stop(instance)
        } finally {
            graph.settings().update { it.copy(fpsOverlay = false) }
        }
    }

    /** Quit Game on 1.16.5's title screen, in screen pixels, for a game drawn at [w]x[h] over the whole screen. */
    private fun quitButton(w: Int, h: Int): Pair<Int, Int> {
        var scale = 1
        while (w / (scale + 1) >= 320 && h / (scale + 1) >= 240) scale++
        val guiW = (w + scale - 1) / scale
        val guiH = (h + scale - 1) / scale
        val gx = guiW / 2 + 2 + 49
        val gy = guiH / 4 + 48 + 72 + 12 + 10
        val bounds = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val long = maxOf(bounds.width(), bounds.height())
        val short = minOf(bounds.width(), bounds.height())
        return (gx.toFloat() * scale / w * long).toInt() to (gy.toFloat() * scale / h * short).toInt()
    }

    private fun gameViewTree(): String = shell("dumpsys activity top").split(Regex("""\n\s*ACTIVITY """)).drop(1)
        .firstOrNull { it.substringBefore(' ').endsWith("/com.phonelauncher.engine.game.GameActivity") }.orEmpty()

    /** No picture yet: the launcher comes back over the game activity to offer the next graphics mode. */
    @Test fun noPictureBringsTheLauncherOverTheGame() = runBlocking {
        val instance = live.installed("Fabric 1.21.4 live", "1.21.4", Loader.FABRIC)
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(20_000) { while (!live.resumed().endsWith(".MainActivity")) delay(200) }
        val launcher = graph.launcher()
        launcher.firstFrameTimeoutMs = NO_PICTURE_AFTER_MS
        try {
            launcher.play(instance.id)
            withTimeout(60_000) { while (!live.resumed().endsWith(".GameActivity")) delay(100) }
            Log.i(TAG, "game activity on top: ${live.resumed()}")
            val state = withTimeout(120_000) { launcher.state.first { it is LaunchState.NoPicture || it is LaunchState.Playing || it.ended() } }
            assertTrue("expected no picture within ${NO_PICTURE_AFTER_MS / 1000} s, got $state", state is LaunchState.NoPicture)
            withTimeout(10_000) { while (!live.resumed().endsWith(".MainActivity")) delay(100) }
            Log.i(TAG, "after no picture: ${live.resumed()}")
            delay(1_000)
            live.shot("no-picture-over-game")
        } finally {
            launcher.firstFrameTimeoutMs = com.phonelauncher.app.launch.LaunchController.FIRST_FRAME_TIMEOUT_MS
            launcher.cancel()
            withTimeout(60_000) { launcher.state.first { it is LaunchState.Idle } }
        }
    }

    /**
     * The overlay lives in the game process, out of the test's reach, so this reads GameActivity's view tree from the
     * activity manager, where FpsOverlayView's toString carries the FPS it shows.
     */
    private suspend fun assertOverlayOverTheGame() {
        val line = Regex("""FpsOverlayView\{[0-9a-f]+ (\S+) \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)[^\}]*\} fps=(\d+)""")
        var found: MatchResult? = null
        var activities = emptyList<String>()
        val end = System.nanoTime() + 15_000_000_000L
        while (found?.groupValues?.get(6)?.toInt()?.let { it > 0 } != true && System.nanoTime() < end) {
            val sections = shell("dumpsys activity top").split(Regex("""\n\s*ACTIVITY """)).drop(1)
            activities = sections.map { it.substringBefore('\n') }
            found = sections.firstOrNull { it.substringBefore(' ').endsWith("/com.phonelauncher.engine.game.GameActivity") }?.let(line::find)
            delay(500)
        }
        assertTrue("no FpsOverlayView in GameActivity's view tree; top activities $activities", found != null)
        val m = found!!
        Log.i(TAG, "overlay in GameActivity: ${m.value}")
        val (flags, l, t, r, b, fps) = m.destructured
        assertEquals("overlay visibility in ${m.value}", 'V', flags[0])
        assertTrue("overlay has no size: ${m.value}", r.toInt() > l.toInt() && b.toInt() > t.toInt())
        assertTrue("overlay shows no FPS: ${m.value}", fps.toInt() > 0)
    }

    private fun shell(command: String): String = ui.executeShellCommand(command).let { pfd ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
    }

    private fun playsToTheTitleScreen(name: String, mc: String, loader: Loader, renderer: RendererId = RendererId.MOBILEGLUES) = runBlocking {
        val instance = live.installed(name, mc, loader, renderer)
        live.play(instance, "title-${loader.name.lowercase()}-$mc-${renderer.id}")
        val session = live.stop(instance)
        val dir = File(session.dirPath)
        val files = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.length() }
        Log.i(TAG, "${instance.name} session ${dir.name}: $files; exit ${session.exit}; stats ${session.stats}")
        for (f in listOf(SessionFiles.SESSION_JSON, SessionFiles.FRAMES_BIN, SessionFiles.EVENTS_JSONL, SessionFiles.PERF_CSV,
            SessionFiles.GC_LOG, SessionFiles.LATEST_LOG, SessionFiles.GAME_OUTPUT, SessionFiles.STATS_CACHE_JSON)) {
            assertTrue("$f missing or empty in $files", (files[f] ?: 0L) > 0L)
        }
        assertFalse("still marked as recording", File(dir, SessionFiles.RECORDING_MARKER).exists())
        assertEquals("exit ${session.exit}", com.phonelauncher.core.model.ExitReason.USER_STOPPED, session.exit?.reason)
        val stats = session.stats!!
        assertTrue("stats $stats", stats.frameCount >= MIN_FRAMES)
    }

    /**
     * Max framerate 30 on vanilla, then Off: options.txt gets maxFps:30 and the session stays at or under 31 FPS, then
     * the player's own maxFps comes back, or the game's default when there was none. Also checks the window: render size from auto-setup's scale, the notch mode, and the
     * heap line's source changing while the game runs.
     */
    @Test fun maxFpsAndWindow() = runBlocking<Unit> {
        graph.settings().update { it.copy(fpsOverlay = true) }
        try {
            val base = live.installed("1.16.5 live", "1.16.5", Loader.VANILLA)
            val before = File(graph.paths().gameDir(base.id), "options.txt").takeIf { it.isFile }?.readText()
                ?.lines()?.firstOrNull { it.startsWith("maxFps:") }
            val limited = base.copy(settings = base.settings.copy(maxFps = 30)).also { graph.instances().update(it) }
            live.play(limited, "maxfps-30-overlay")
            val window = gameWindowAttrs()
            Log.i(TAG, "game window: $window")
            assertTrue("cutout mode in $window", "layoutInDisplayCutoutMode=shortEdges" in window || "layoutInDisplayCutoutMode=always" in window)
            val ring = newestRing()
            val first = RingLiveStats.flow(ring).first { it.heapMaxBytes > 0 }
            delay(3_000)
            val later = RingLiveStats.flow(ring).first { it.heapMaxBytes > 0 }
            Log.i(TAG, "heap ${first.heapUsedBytes / MB} -> ${later.heapUsedBytes / MB} of ${later.heapMaxBytes / MB} MB")
            assertTrue("heap reading never changed", first.heapUsedBytes != later.heapUsedBytes)
            val limitedSession = live.stop(limited)
            val options = File(graph.paths().gameDir(limited.id), "options.txt").readText()
            assertTrue("options.txt: ${options.lines().filter { "maxFps" in it }}", "maxFps:30" in options.lines())
            checkRenderSize(limited, options)
            val limitedFps = 1000 / limitedSession.stats!!.medianFrameMs
            Log.i(TAG, "max framerate 30: median ${"%.1f".format(limitedFps)} FPS; ${limitedSession.stats}")
            assertTrue("median $limitedFps FPS with a limit of 30", limitedFps <= 31)

            val off = limited.copy(settings = limited.settings.copy(maxFps = null)).also { graph.instances().update(it) }
            live.play(off, "maxfps-off")
            val offSession = live.stop(off)
            val offOptions = File(graph.paths().gameDir(off.id), "options.txt").readText()
            val after = offOptions.lines().filter { it.startsWith("maxFps:") }
            if (before != null) assertEquals("options.txt", listOf(before), after)
            else assertTrue("options.txt: $after", "maxFps:30" !in after)
            Log.i(TAG, "max framerate off: median ${"%.1f".format(1000 / offSession.stats!!.medianFrameMs)} FPS; ${offSession.stats}")
        } finally {
            graph.settings().update { it.copy(fpsOverlay = false) }
        }
    }

    /** The render size the game got against auto-setup's scale of the full screen. */
    private suspend fun checkRenderSize(instance: Instance, options: String) {
        val device = graph.profiler().current()
        val scale = graph.autoSetup().recommend(device, instance).display.resolutionScale
        val metrics = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val long = maxOf(metrics.width(), metrics.height())
        val short = minOf(metrics.width(), metrics.height())
        val w = options.lines().first { it.startsWith("overrideWidth:") }.substringAfter(':').toInt()
        val h = options.lines().first { it.startsWith("overrideHeight:") }.substringAfter(':').toInt()
        Log.i(TAG, "screen ${long}x$short (profile short side ${device.screenShortSidePx}), scale $scale, game window ${w}x$h")
        assertEquals(com.phonelauncher.engine.game.GameActivity.friendly(long, scale), w)
        assertEquals(com.phonelauncher.engine.game.GameActivity.friendly(short, scale), h)
    }

    private fun newestRing(): File = File(graph.paths().cacheDir, "engine-launch").listFiles().orEmpty()
        .map { GameChannel(it).ring }.filter { it.isFile }.maxBy { it.lastModified() }

    private fun gameWindowAttrs(): String {
        val pfd = ui.executeShellCommand("dumpsys window windows")
        val out = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
        val start = out.indexOf("GameActivity}:")
        if (start < 0) return "no GameActivity window"
        return out.substring(start).lineSequence().take(12).firstOrNull { "mAttrs=" in it }?.trim() ?: "no attrs"
    }

    private companion object {
        const val TAG = LivePlay.TAG
        const val MB = 1024L * 1024
        const val NO_PICTURE_AFTER_MS = 3_000L
        const val MIN_FRAMES = 100
    }
}
