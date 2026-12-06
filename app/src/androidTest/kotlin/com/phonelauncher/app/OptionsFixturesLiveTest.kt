package com.phonelauncher.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Display
import kotlin.math.abs
import kotlin.math.ceil
import com.phonelauncher.core.model.Instance
import com.phonelauncher.engine.controls.Hotbar
import kotlinx.coroutines.withTimeoutOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Starts each vanilla version once and keeps the options.txt the game itself wrote, to files/options-fixtures/<version>.txt
 * (what is on disk at the title screen), <version>.pre.txt (what the launcher left before the game started, when there was
 * a file) and <version>.after.txt (after the launcher stopped the game, when that differs). Needs `-e liveNetwork true`;
 * `-e cases 1.7.10,1.12.2` picks versions.
 */
@RunWith(AndroidJUnit4::class)
class OptionsFixturesLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val out = File(live.context.filesDir, "options-fixtures")
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test
    fun keepOptions() = runBlocking {
        out.mkdirs()
        val versions = InstrumentationRegistry.getArguments().getString("cases")?.split(',')?.map { it.trim() } ?: error("pass -e cases")
        for (v in versions) {
            val instance = live.installedAsIs("Options $v", v, Loader.VANILLA)
            val options = File(graph.paths().gameDir(instance.id), "options.txt")
            try {
                options.takeIf { it.isFile }?.copyTo(File(out, "$v.pre.txt"), overwrite = true)
                val launcher = graph.launcher()
                launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
                launcher.play(instance.id)
                val state = withTimeout(LivePlay.FIRST_FRAME_MS + 60_000) {
                    launcher.state.first { it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended() }
                }
                Log.i(TAG, "$v: $state")
                val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
                withTimeout(LivePlay.TITLE_MS) {
                    while (!log.isFile || LivePlay.TITLE_LINE !in log.readText()) {
                        check(launcher.state.value is LaunchState.Playing) { "the game ended: ${launcher.state.value}" }
                        PageSizeNotice.dismiss()
                        delay(1_000)
                    }
                }
                repeat(15) { PageSizeNotice.dismiss(); delay(1_000) }
                saveByMenu(instance, v)
                if (options.isFile) options.copyTo(File(out, "$v.txt"), overwrite = true) else Log.w(TAG, "$v: no options.txt at the title")
                live.stop(instance)
                if (options.isFile && (!File(out, "$v.txt").isFile || options.readText() != File(out, "$v.txt").readText())) {
                    options.copyTo(File(out, "$v.after.txt"), overwrite = true)
                }
                Log.i(TAG, "$v: kept ${File(out, "$v.txt").isFile}")
            } catch (e: Throwable) {
                Log.e(TAG, "$v failed", e)
                File(out, "$v.failed").writeText("$e")
                runCatching { live.stop(instance) }
            } finally {
                graph.instances().delete(instance.id)
            }
        }
    }


    /** The game writes options.txt when the Options screen closes: Escape out of any first-run screen, Options, Done. */
    private suspend fun saveByMenu(instance: Instance, v: String) {
        repeat(2) { sh("input keyevent 4"); delay(1_500) }
        val title = rows(menuButtons(instance, v, "title"))
        val bottom = title.lastOrNull()
        if (bottom != null && bottom.size >= 2 && title.size >= 3) tap(bottom.minBy { it.left }, "options")
        else tapGui(instance, { w -> w / 2f - 51 }, { h -> h / 4f + 132 }, "options")
        delay(3_000)
        val screen = menuButtons(instance, v, "options")
        val done = screen.maxWithOrNull(compareBy<Rect> { it.top }.thenBy { it.width() })
        if (done != null) tap(done, "done") else tapGui(instance, { w -> w / 2f }, { h -> h - 27f }, "done")
        delay(3_000)
        menuButtons(instance, v, "back")
    }

    private suspend fun menuButtons(instance: Instance, v: String, step: String): List<Rect> {
        val dir = File(graph.paths().gameDir(instance.id), "screenshots")
        val before = dir.list().orEmpty().toSet()
        sh("input keyevent ${android.view.KeyEvent.KEYCODE_F2}")
        val shot = withTimeoutOrNull(10_000) { newScreenshot(dir, before) }
        if (shot == null) { Log.w(TAG, "$v: $step: no screenshot"); return emptyList() }
        val (file, bitmap) = shot
        file.copyTo(File(out, "$v-$step.png"), overwrite = true)
        file.delete()
        val ratio = screenLongSide().toFloat() / maxOf(bitmap.width, bitmap.height)
        val found = MenuButtons.find(bitmap).map { Rect((it.left * ratio).toInt(), (it.top * ratio).toInt(), (it.right * ratio).toInt(), (it.bottom * ratio).toInt()) }
        Log.i(TAG, "$v: $step buttons ${found.joinToString { it.toShortString() }}")
        return found
    }

    private suspend fun newScreenshot(dir: File, before: Set<String>): Pair<File, Bitmap> {
        while (true) {
            check(graph.launcher().state.value is LaunchState.Playing) { "the game ended" }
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

    private fun tap(button: Rect, what: String) {
        Log.i(TAG, "tap $what at ${button.centerX()},${button.centerY()}")
        sh("input tap ${button.centerX()} ${button.centerY()}")
    }

    private fun tapGui(instance: Instance, gx: (Float) -> Float, gy: (Float) -> Float, what: String) {
        val opts = File(graph.paths().gameDir(instance.id), "options.txt").readLines()
            .mapNotNull { l -> l.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
        val fbW = opts["overrideWidth"]!!.toInt()
        val fbH = opts["overrideHeight"]!!.toInt()
        val s = Hotbar.guiScale(opts["guiScale"]?.toIntOrNull() ?: 0, fbW, fbH)
        val w = ceil(fbW / s.toDouble()).toFloat()
        val h = ceil(fbH / s.toDouble()).toFloat()
        val ratio = screenLongSide().toFloat() / maxOf(fbW, fbH)
        Log.i(TAG, "no buttons in the screenshot, tap $what by layout")
        sh("input tap ${(gx(w) * s * ratio).toInt()} ${(gy(h) * s * ratio).toInt()}")
    }

    private fun screenLongSide(): Int {
        val size = Point().also { live.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
        return maxOf(size.x, size.y)
    }

    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }

    private companion object {
        const val TAG = "OptionsFixtures"
    }
}
