package com.phonelauncher.app

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.VersionType
import com.phonelauncher.engine.controls.Hotbar
import com.phonelauncher.engine.frames.RingLiveStats
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.launch.OptionsTxt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Live: each case is created and installed through the app, started with the renderer auto-setup picks, taken from
 * the title screen into a new world by tapping the menus, and stopped. A case passes ("ok") when a screenshot shows the
 * world drawn and another one 20 s later still does; "black" is a world never drawn, "lost" one that stopped being drawn.
 * Needs `-e liveNetwork true`. `-e cases 1.12.2:forge,latest` picks cases; the default is [CASES]. A suffix such as
 * `@angle` sets that renderer the way a player overrides it, instead of auto-setup's pick. Every case runs
 * even when an earlier one fails, and the rows go to the log under [TAG] and to files/matrix/results.tsv.
 */
@RunWith(AndroidJUnit4::class)
class LaunchMatrixLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val out = File(live.context.filesDir, "matrix")

    data class Row(
        val case: String,
        var version: String = "",
        var loader: String = "",
        var renderer: String = "-",
        var title: Boolean = false,
        var world: Boolean = false,
        var picture: String = "-",
        var seconds: Long = 0,
        var failure: String = "",
    ) {
        fun tsv() = listOf(case, version, loader, renderer, yes(title), yes(world), picture, seconds, failure.replace('\t', ' ')).joinToString("\t")
        private fun yes(b: Boolean) = if (b) "yes" else "no"
    }

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun launchMatrix(): Unit = runBlocking {
        val cases = InstrumentationRegistry.getArguments().getString("cases")?.split(',')?.map { it.trim() } ?: CASES
        out.mkdirs()
        val rows = cases.map { case -> Row(case).also { run(it) }.also { row ->
            Log.i(TAG, "row\t${row.tsv()}")
            File(out, "results.tsv").appendText(row.tsv() + "\n")
        } }
        Log.i(TAG, "case\tversion\tloader\trenderer\ttitle\tworld\tpicture\tseconds\tfailure")
        rows.forEach { Log.i(TAG, it.tsv()) }
        assertTrue(rows.filter { it.picture != "ok" }.joinToString("\n") { it.tsv() }, rows.all { it.picture == "ok" })
    }

    private suspend fun run(row: Row) {
        val launcher = graph.launcher()
        var instance: Instance? = null
        try {
            val parts = row.case.substringBefore('@').split(':')
            val renderer = row.case.substringAfter('@', "").takeIf { it.isNotEmpty() }?.let(::RendererId)
            val mc = if (parts[0] == "latest") latestRelease() else parts[0]
            val loader = parts.getOrNull(1)?.substringBefore('+')?.let { Loader.valueOf(it.uppercase()) } ?: Loader.VANILLA
            val mods = parts.getOrNull(1)?.split('+')?.drop(1).orEmpty()
            row.version = mc
            row.loader = loader.name.lowercase() + mods.joinToString("") { "+$it" }
            instance = if (renderer == null) live.installedAsIs("Matrix ${row.case}", mc, loader) else live.installed("Matrix ${row.case}", mc, loader, renderer)
            mods.forEach { addMod(instance, it) }
            presetOptions(instance)
            val started = System.nanoTime()
            launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
            launcher.play(instance.id)
            val state = withTimeout(LivePlay.FIRST_FRAME_MS + 60_000) {
                launcher.state.first { it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended() }
            }
            val channel = newestChannel()
            row.renderer = channel?.let { runCatching<String> { GameLaunchSpec.json.decodeFromString(GameLaunchSpec.serializer(), File(it, GameLaunchSpec.CLAIMED_FILE_NAME).readText()).renderer.id }.getOrNull() } ?: "?"
            check(state is LaunchState.Playing) { "no first frame: $state" }
            val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
            waitFor(log, LivePlay.TITLE_MS, LivePlay.TITLE_LINE)
            steady(GameChannel(channel!!).ring)
            onScreen()
            row.title = true
            shot(row, "title")
            enterWorld(instance, log)
            row.world = true
            delay(10_000)
            val (drawn, first) = awaitDrawn()
            first?.let { save(it, row, "world") }
            if (!drawn) {
                row.picture = "black"
            } else {
                delay(DRAWN_AGAIN_MS)
                try {
                    onScreen()
                    val second = ui.takeScreenshot()
                    second?.let { save(it, row, "world20") }
                    row.picture = if (second != null && drawn(second)) "ok" else "lost"
                } catch (e: IllegalStateException) {
                    row.picture = "lost"
                    row.failure = "${e.message}"
                }
            }
            row.seconds = (System.nanoTime() - started) / 1_000_000_000
        } catch (t: Throwable) {
            row.failure = "${t.javaClass.simpleName}: ${t.message?.lineSequence()?.firstOrNull()}"
            Log.w(TAG, "${row.case} failed", t)
        } finally {
            if (row.failure.isNotEmpty() || row.picture != "ok") instance?.let { row.failure = listOf(row.failure, logHint(it)).filter { s -> s.isNotBlank() }.joinToString(" | ") }
            runCatching { live.stop(instance ?: return@runCatching) }.onFailure { Log.w(TAG, "stop ${row.case}", it) }
            instance?.let { keepLogsAndDelete(row, it) }
            forceStopGame()
        }
    }

    /**
     * Singleplayer on the title screen (Escape back to it first on a retry), then Create New World on the world list
     * (when there is one) and Create New World on the create screen. Buttons are found in the game's own screenshot,
     * which works at any GUI scale; when it shows no menu (gl4es saves black ones), the tap goes where Minecraft's
     * layout puts the button.
     */
    private suspend fun enterWorld(instance: Instance, log: File) {
        var step = 0
        repeat(3) { attempt ->
            alive()
            if (attempt > 0) repeat(3) { sh("input keyevent 4"); delay(1_500) }
            val title = menuButtons(instance, ++step)
            val singleplayer = title.filter { it.width() >= title.maxOf { b -> b.width() } * 9 / 10 }.minByOrNull { it.top }
            if (singleplayer != null) tap(instance, singleplayer, "singleplayer") else tapGui(instance, { w -> w / 2f }, { h -> h / 4f + 58 }, "singleplayer")
            delay(6_000)
            for (menu in 0 until 3) {
                if (serverStarting(log)) break
                val rows = rows(menuButtons(instance, ++step))
                val bottom = rows.lastOrNull()
                when {
                    bottom != null && bottom.size >= 4 && rows.size >= 2 -> tap(instance, rows[rows.size - 2].maxBy { it.left }, "world list create")
                    bottom != null && bottom.size == 2 -> create(instance, log) { tap(instance, bottom.minBy { it.left }, "create screen create") }
                    menu == 0 -> tapGui(instance, { w -> w / 2f + 79 }, { h -> h - 42f }, "world list create")
                    else -> create(instance, log) { tapGui(instance, { w -> w / 2f - 79 }, { h -> h - 18f }, "create screen create") }
                }
                delay(6_000)
            }
            val server = withTimeoutOrNull(45_000) {
                while (!serverStarting(log)) { alive(); PageSizeNotice.dismiss(); delay(1_000) }
            }
            if (server != null) {
                waitFor(log, WORLD_MS, "joined the game")
                return
            }
            Log.w(TAG, "${instance.name}: no world after attempt ${attempt + 1}")
            live.shot("matrix-miss-${instance.minecraftVersion}-${attempt + 1}")
        }
        error("the menus did not lead into a world")
    }

    private fun serverStarting(log: File) = log.isFile && log.readText().let { text -> SERVER_LINES.any { it in text } }

    /**
     * Buttons on the game's current screen, from its own F2 screenshot: that reads the game's framebuffer, where a
     * screenshot of the phone's screen can catch a frame without the menu.
     * Each one is kept as a numbered step of the case, and the buttons come back in screen pixels.
     */
    private suspend fun menuButtons(instance: Instance, step: Int): List<Rect> {
        val dir = File(graph.paths().gameDir(instance.id), "screenshots")
        val before = dir.list().orEmpty().toSet()
        sh("input keyevent ${android.view.KeyEvent.KEYCODE_F2}")
        val shot = withTimeoutOrNull(10_000) { newScreenshot(dir, before) }
        if (shot == null) {
            Log.w(TAG, "${instance.name}: step $step: the game saved no screenshot")
            return emptyList()
        }
        val (file, bitmap) = shot
        file.copyTo(File(out, "${fileName(instance.name.removePrefix("Matrix "))}-step$step.png"), overwrite = true)
        file.delete()
        val ratio = screenLongSide().toFloat() / maxOf(bitmap.width, bitmap.height)
        val found = MenuButtons.find(bitmap).map { Rect((it.left * ratio).toInt(), (it.top * ratio).toInt(), (it.right * ratio).toInt(), (it.bottom * ratio).toInt()) }
        Log.i(TAG, "${instance.name}: step $step buttons ${found.joinToString { it.toShortString() }}")
        return found
    }

    private suspend fun newScreenshot(dir: File, before: Set<String>): Pair<File, Bitmap> {
        while (true) {
            alive()
            val file = dir.listFiles().orEmpty().firstOrNull { it.name !in before && it.name.endsWith(".png") }
            if (file != null) {
                val length = file.length()
                delay(400)
                if (length > 0 && file.length() == length) BitmapFactory.decodeFile(file.path)?.let { return file to it }
            }
            delay(300)
        }
    }

    /** Buttons grouped into rows by their top edge, top to bottom. */
    private fun rows(buttons: List<Rect>): List<List<Rect>> =
        buttons.sortedBy { it.top }.fold(mutableListOf<MutableList<Rect>>()) { rows, b ->
            rows.lastOrNull()?.takeIf { abs(it[0].top - b.top) <= it[0].height() / 4 }?.add(b) ?: rows.add(mutableListOf(b))
            rows
        }

    /**
     * Taps Create New World. lwjgl3ify's games ignore that tap while the name field takes text, so when no world
     * starts, Enter creates it, as the create screen allows.
     */
    private suspend fun create(instance: Instance, log: File, tap: () -> Unit) {
        tap()
        if (withTimeoutOrNull(6_000) { while (!serverStarting(log)) delay(500) } != null) return
        Log.i(TAG, "${instance.name}: no world from the tap, pressing Enter")
        sh("input keyevent ${android.view.KeyEvent.KEYCODE_ENTER}")
    }

    private fun tap(instance: Instance, button: Rect, what: String) {
        Log.i(TAG, "${instance.name}: tap $what at ${button.centerX()},${button.centerY()} (button ${button.toShortString()})")
        sh("input tap ${button.centerX()} ${button.centerY()}")
    }

    /** Taps a point given in Minecraft's scaled GUI units, from the window size and guiScale in options.txt. */
    private fun tapGui(instance: Instance, gx: (Float) -> Float, gy: (Float) -> Float, what: String) {
        val opts = File(graph.paths().gameDir(instance.id), "options.txt").readLines()
            .mapNotNull { l -> l.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
        val fbW = opts["overrideWidth"]!!.toInt()
        val fbH = opts["overrideHeight"]!!.toInt()
        val s = Hotbar.guiScale(opts["guiScale"]?.toIntOrNull() ?: 0, fbW, fbH)
        val w = ceil(fbW / s.toDouble()).toFloat()
        val h = ceil(fbH / s.toDouble()).toFloat()
        val ratio = screenLongSide().toFloat() / maxOf(fbW, fbH)
        val x = (gx(w) * s * ratio).toInt()
        val y = (gy(h) * s * ratio).toInt()
        Log.i(TAG, "${instance.name}: no buttons in the screenshot, tap $what by layout at gui ${gx(w)},${gy(h)} of ${w}x$h (scale $s) -> $x,$y")
        sh("input tap $x $y")
    }

    /** The game fills the whole display, where resources' display metrics leave out the navigation bar on older Android. */
    private fun screenLongSide(): Int {
        val size = Point().also { live.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
        return maxOf(size.x, size.y)
    }

    private suspend fun waitFor(log: File, ms: Long, vararg lines: String): String = withTimeout(ms) {
        while (true) {
            alive()
            PageSizeNotice.dismiss()
            val text = if (log.isFile) log.readText() else ""
            lines.firstOrNull { it in text }?.let { return@withTimeout it }
            delay(1_000)
        }
        @Suppress("UNREACHABLE_CODE") ""
    }

    private suspend fun steady(ring: File) = withTimeout(LivePlay.TITLE_MS) {
        var since = Long.MAX_VALUE
        RingLiveStats.flow(ring).first { stats ->
            alive()
            PageSizeNotice.dismiss()
            val now = System.nanoTime()
            if (stats.fps <= 0f) since = Long.MAX_VALUE else if (since == Long.MAX_VALUE) since = now
            now - since >= 8_000_000_000L
        }
    }

    /**
     * The pixel check only means something while the game itself is on screen: a lit home screen or launcher page
     * would pass it. So the game process must be alive, the launcher must say Playing, and the game's activity must be on top.
     */
    private fun onScreen() {
        alive()
        val am = live.context.getSystemService(ActivityManager::class.java)
        check(am.runningAppProcesses.orEmpty().any { it.processName.endsWith(":game") }) { "the game process is gone" }
        val top = live.resumed()
        check(top.endsWith(".GameActivity")) { "the game's activity is not on top: '$top'" }
    }

    private fun alive() = check(graph.launcher().state.value is LaunchState.Playing) { "the game ended: ${graph.launcher().state.value}" }

    /** Skips first-run screens that would sit in front of the title screen's buttons. */
    private fun presetOptions(instance: Instance) {
        val f = File(graph.paths().gameDir(instance.id), "options.txt").apply { parentFile!!.mkdirs() }
        val updates = mapOf("onboardAccessibility" to "false", "pauseOnLostFocus" to "false", "tutorialStep" to "none", "skipMultiplayerWarning" to "true")
        f.writeText(OptionsTxt.rewrite(if (f.isFile) f.readText() else null, updates))
    }

    private suspend fun addMod(instance: Instance, slug: String, seen: MutableSet<String> = mutableSetOf()) {
        if (!seen.add(slug)) return
        val meta = graph.mods().versions(slug, instance).first()
        if (graph.modInstaller().installed(instance).any { it.fileName == meta.fileName }) return
        graph.modInstaller().install(graph.modInstaller().fetch(meta), meta, instance)
        Log.i(TAG, "${instance.name}: added ${meta.name} ${meta.version}")
        meta.dependencies.filter { it.kind == DependencyKind.REQUIRED && it.projectId != null }.forEach { addMod(instance, it.projectId!!, seen) }
    }

    private suspend fun latestRelease() = graph.versions().minecraftVersions().filter { it.type == VersionType.RELEASE }.maxBy { it.releaseTimeEpochMs }.id

    private fun newestChannel(): File? = File(graph.paths().cacheDir, "engine-launch").listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.lastModified() }

    /**
     * Copies the newest session's logs to files/matrix/logs/<case>, then deletes the instance: a sweep installs dozens
     * of games, and an emulator's data partition holds only a few.
     */
    private suspend fun keepLogsAndDelete(row: Row, instance: Instance) = runCatching {
        val session = graph.paths().sessionsDir(instance.id).listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.name }
        val to = File(out, "logs/${fileName(row.case)}").apply { deleteRecursively(); mkdirs() }
        session?.listFiles().orEmpty().filter { it.isFile && it.length() < 4_000_000 }.forEach { it.copyTo(File(to, it.name), overwrite = true) }
        val gameDir = graph.paths().gameDir(instance.id)
        File(gameDir, "logs/latest.log").takeIf { it.isFile }?.copyTo(File(to, "game-latest.log"), overwrite = true)
        File(gameDir, "crash-reports").listFiles().orEmpty().maxByOrNull { it.lastModified() }?.copyTo(File(to, "crash-report.txt"), overwrite = true)
        graph.instances().delete(instance.id)
    }.onFailure { Log.w(TAG, "keep logs of ${row.case}", it) }

    /** The last error-looking line of the game's log or the engine's native crash note. */
    private fun logHint(instance: Instance): String {
        val crash = newestChannel()?.let { GameChannel(it).crashFile }?.takeIf { it.isFile }?.readLines()?.firstOrNull { it.isNotBlank() }
        val log = File(graph.paths().gameDir(instance.id), "logs/latest.log").takeIf { it.isFile }?.readLines().orEmpty()
        val err = log.lastOrNull { Regex("""/(ERROR|FATAL)\]|Exception|Error:""").containsMatchIn(it) }
        return listOfNotNull(crash?.let { "native: $it" }, err?.let { "log: ${it.take(300)}" }, "last: ${log.lastOrNull()?.take(200)}".takeIf { log.isNotEmpty() }).joinToString(" | ")
    }

    /** Kills what is left of the game process, the way a force-stop of the game would. */
    private fun forceStopGame() {
        val am = live.context.getSystemService(ActivityManager::class.java)
        am.runningAppProcesses.orEmpty().filter { it.processName.endsWith(":game") }.forEach {
            Log.i(TAG, "killing leftover ${it.processName} ${it.pid}")
            android.os.Process.killProcess(it.pid)
        }
    }

    private fun shot(row: Row, kind: String) {
        val bitmap = ui.takeScreenshot() ?: return
        save(bitmap, row, kind)
    }

    private fun save(bitmap: Bitmap, row: Row, kind: String) {
        val file = File(out, "${fileName(row.case)}-$kind.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${file.path}")
    }

    /**
     * The first screenshot, within a minute, in which the world is drawn (see [drawn]).
     */
    private suspend fun awaitDrawn(): Pair<Boolean, Bitmap?> {
        val end = System.nanoTime() + 60_000_000_000L
        var last: Bitmap? = null
        while (System.nanoTime() < end) {
            PageSizeNotice.dismiss()
            onScreen()
            val shot = ui.takeScreenshot()
            if (shot != null) {
                last = shot
                if (drawn(shot)) return true to shot
            }
            delay(3_000)
        }
        return false to last
    }

    private fun drawn(shot: Bitmap): Boolean {
        val px = IntArray(shot.width * shot.height).also { shot.getPixels(it, 0, shot.width, 0, 0, shot.width, shot.height) }
        return WorldPicture.drawn(shot.width, shot.height, px)
    }

    private fun fileName(case: String) = case.replace(Regex("[^A-Za-z0-9.+-]"), "_")

    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }

    companion object {
        const val TAG = "LaunchMatrix"
        const val DRAWN_AGAIN_MS = 20_000L
        const val WORLD_MS = 15 * 60_000L
        val SERVER_LINES = arrayOf("Starting integrated minecraft server", "Preparing start region", "joined the game")
        val CASES = listOf(
            "1.12.2", "1.13", "1.13.2", "1.14", "1.16.5", "1.17", "1.17.1", "1.18", "1.20.4", "1.20.5", "1.21.4", "1.21.5", "1.21.11",
            "26.1", "26.2", "26.3",
            "1.7.10:forge", "1.12.2:forge", "1.13.2:forge", "1.16.5:forge", "1.17.1:forge", "1.20.1:forge",
            "1.20.2:neoforge", "1.21.1:neoforge", "1.16.5:fabric", "1.17:fabric", "1.21.1:fabric",
        )
    }
}
