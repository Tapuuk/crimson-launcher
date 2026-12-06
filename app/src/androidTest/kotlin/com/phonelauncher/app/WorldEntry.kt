package com.phonelauncher.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.engine.controls.Hotbar
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Taps a game from its title screen into a new world: Singleplayer, Create New World on the list, Create New World on the
 * create screen. Buttons are found in the game's own F2 screenshot, which works at any GUI scale; when it shows no menu
 * (gl4es saves black ones), the tap goes where Minecraft's layout puts the button. Each screen is kept as
 * `<out>/<tag>-stepN.png`. The same flow as LaunchMatrixLiveTest, for the modpack run.
 */
class WorldEntry(private val live: LivePlay, private val out: File, private val tag: String) {
    private val graph = live.graph
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    /**
     * [titleWaitMs]: a big pack logs "Sound engine started" minutes before its title screen, so the taps wait until a
     * screenshot shows buttons, for up to this long. Zero starts at once.
     */
    suspend fun enterWorld(instance: Instance, log: File, titleWaitMs: Long = 0) {
        out.mkdirs()
        var step = 0
        val until = System.nanoTime() + titleWaitMs * 1_000_000
        while (System.nanoTime() < until) {
            alive()
            if (menuButtons(instance, 0).orEmpty().size >= 2) break
            delay(10_000)
        }
        repeat(4) { attempt ->
            alive()
            if (attempt > 0) repeat(3) { sh("input keyevent 4"); delay(1_500) }
            val title = menuButtons(instance, ++step)
            if (title == null) { delay(5_000); return@repeat }
            val singleplayer = title.filter { it.width() >= title.maxOf { b -> b.width() } * 9 / 10 }.minByOrNull { it.top }
            if (singleplayer != null) tap(singleplayer, "singleplayer") else tapGui(instance, { w -> w / 2f }, { h -> h / 4f + 58 }, "singleplayer")
            delay(6_000)
            for (menu in 0 until 3) {
                if (serverStarting(log)) break
                val screen = menuButtons(instance, ++step)
                if (screen == null) { delay(5_000); continue }
                val rows = rows(screen)
                val bottom = rows.lastOrNull()
                when {
                    bottom != null && bottom.size >= 4 && rows.size >= 2 -> tap(rows[rows.size - 2].maxBy { it.left }, "world list create")
                    bottom != null && bottom.size == 2 -> create(log) { tap(bottom.minBy { it.left }, "create screen create") }
                    menu == 0 -> tapGui(instance, { w -> w / 2f + 79 }, { h -> h - 42f }, "world list create")
                    else -> create(log) { tapGui(instance, { w -> w / 2f - 79 }, { h -> h - 18f }, "create screen create") }
                }
                delay(6_000)
            }
            val server = withTimeoutOrNull(45_000) {
                while (!serverStarting(log)) { alive(); PageSizeNotice.dismiss(); delay(1_000) }
            }
            if (server != null) return
            Log.w(TAG, "$tag: no world after attempt ${attempt + 1}")
            live.shot("modpacks-$tag-miss-${attempt + 1}")
        }
        error("the menus did not lead into a world")
    }

    /**
     * Taps Options... on the title screen, then Video Settings..., which sits four grid rows above Done on every
     * 1.21 options screen.
     */
    suspend fun openVideoSettings(instance: Instance) {
        out.mkdirs()
        val title = rows(checkNotNull(menuButtons(instance, 1)) { "no title screen screenshot" })
        tap(title.last().minBy { it.left }, "options")
        delay(3_000)
        val options = rows(checkNotNull(menuButtons(instance, 2)) { "no options screen screenshot" })
        check(options.size >= 6 && options.last().size == 1) { "not the options screen: $options" }
        tap(options[options.size - 5].minBy { it.left }, "video settings")
    }

    /** The first screenshot, within a minute, in which the world is drawn (see [WorldPicture]). */
    suspend fun awaitDrawn(): Pair<Boolean, Bitmap?> {
        val end = System.nanoTime() + 60_000_000_000L
        var last: Bitmap? = null
        while (System.nanoTime() < end) {
            PageSizeNotice.dismiss()
            alive()
            val shot = ui.takeScreenshot()
            if (shot != null) {
                last = shot
                if (drawn(shot)) return true to shot
            }
            delay(3_000)
        }
        return false to last
    }

    /** Holds the on-screen jump button for [ms]: a new world can spawn the player under water, which no frame check reads as a world. */
    fun swimUp(ms: Long) {
        val size = Point().also { live.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
        val x = maxOf(size.x, size.y) * 925 / 1000
        val y = minOf(size.x, size.y) * 411 / 1000
        Log.i(TAG, "$tag: hold jump at $x,$y for $ms ms")
        sh("input swipe $x $y $x $y $ms")
    }

    fun drawn(shot: Bitmap): Boolean {
        val px = IntArray(shot.width * shot.height).also { shot.getPixels(it, 0, shot.width, 0, 0, shot.width, shot.height) }
        return WorldPicture.drawn(shot.width, shot.height, px)
    }

    private fun alive() = check(graph.launcher().state.value is LaunchState.Playing) { "the game ended: ${graph.launcher().state.value}" }

    private fun serverStarting(log: File) = log.isFile && log.readText().let { text -> SERVER_LINES.any { it in text } }

    /** The buttons on screen, or null when the game saved no screenshot: a slow game answers F2 late, and a blind tap can hit Quit Game. */
    private suspend fun menuButtons(instance: Instance, step: Int): List<Rect>? {
        val dir = File(graph.paths().gameDir(instance.id), "screenshots")
        val before = dir.list().orEmpty().toSet()
        sh("input keyevent ${android.view.KeyEvent.KEYCODE_F2}")
        val shot = withTimeoutOrNull(SCREENSHOT_MS) { newScreenshot(dir, before) }
        if (shot == null) {
            Log.w(TAG, "$tag: step $step: the game saved no screenshot")
            return null
        }
        val (file, bitmap) = shot
        file.copyTo(File(out, "$tag-step$step.png"), overwrite = true)
        file.delete()
        val ratio = screenLongSide().toFloat() / maxOf(bitmap.width, bitmap.height)
        val found = MenuButtons.find(bitmap).map { Rect((it.left * ratio).toInt(), (it.top * ratio).toInt(), (it.right * ratio).toInt(), (it.bottom * ratio).toInt()) }
        Log.i(TAG, "$tag: step $step buttons ${found.joinToString { it.toShortString() }}")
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

    private fun rows(buttons: List<Rect>): List<List<Rect>> =
        buttons.sortedBy { it.top }.fold(mutableListOf<MutableList<Rect>>()) { rows, b ->
            rows.lastOrNull()?.takeIf { abs(it[0].top - b.top) <= it[0].height() / 4 }?.add(b) ?: rows.add(mutableListOf(b))
            rows
        }

    /** lwjgl3ify's games ignore the tap while the name field takes text, so when no world starts, Enter creates it. */
    private suspend fun create(log: File, tap: () -> Unit) {
        tap()
        if (withTimeoutOrNull(6_000) { while (!serverStarting(log)) delay(500) } != null) return
        Log.i(TAG, "$tag: no world from the tap, pressing Enter")
        sh("input keyevent ${android.view.KeyEvent.KEYCODE_ENTER}")
    }

    private fun tap(button: Rect, what: String) {
        Log.i(TAG, "$tag: tap $what at ${button.centerX()},${button.centerY()}")
        sh("input tap ${button.centerX()} ${button.centerY()}")
    }

    private fun tapGui(instance: Instance, gx: (Float) -> Float, gy: (Float) -> Float, what: String) {
        val opts = File(graph.paths().gameDir(instance.id), "options.txt").readLines()
            .mapNotNull { l -> l.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
        val fbW = opts.getValue("overrideWidth").toInt()
        val fbH = opts.getValue("overrideHeight").toInt()
        val s = Hotbar.guiScale(opts["guiScale"]?.toIntOrNull() ?: 0, fbW, fbH)
        val w = ceil(fbW / s.toDouble()).toFloat()
        val h = ceil(fbH / s.toDouble()).toFloat()
        val ratio = screenLongSide().toFloat() / maxOf(fbW, fbH)
        val x = (gx(w) * s * ratio).toInt()
        val y = (gy(h) * s * ratio).toInt()
        Log.i(TAG, "$tag: no buttons in the screenshot, tap $what by layout -> $x,$y")
        sh("input tap $x $y")
    }

    private fun screenLongSide(): Int {
        val size = Point().also { live.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
        return maxOf(size.x, size.y)
    }

    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }

    private companion object {
        const val TAG = "WorldEntry"
        const val SCREENSHOT_MS = 150_000L
        val SERVER_LINES = arrayOf("Starting integrated minecraft server", "Preparing start region", "joined the game")
    }
}
