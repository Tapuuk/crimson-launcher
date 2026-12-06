package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The Game tab's Custom card: under a preset the option rows are locked, after tapping Custom a slider drag writes the
 * new value to options.txt. Screenshots of both states go to files/custom-shots.
 */
@RunWith(AndroidJUnit4::class)
class GameCustomOptionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val shots = File(context.filesDir, "custom-shots")
    private val created = mutableListOf<String>()

    @Before fun setUp() = runBlocking {
        graph.startup().awaitMaintenance()
        graph.settings().update { it.copy(firstRunDone = true) }
        shots.deleteRecursively()
        shots.mkdirs()
        Unit
    }

    @After fun cleanUp() {
        runBlocking { created.forEach { id -> graph.instances().get(id)?.let { graph.instances().delete(id) } } }
    }

    @Test fun customUnlocksTheOptionsAndAnEditReachesOptionsTxt() = runBlocking {
        val name = "Custom ${System.nanoTime() % 10_000}"
        val instance = graph.instances().create(name, "1.21.1", Loader.FABRIC, "0.16.9", modpackSource = null).copy(installed = true)
        graph.instances().update(instance)
        created += instance.id
        val options = File(graph.paths().gameDir(instance.id), "options.txt")
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.waitForIdle()
        PageSizeNotice.dismiss()
        tap(name, 20_000)
        tapTab("Game", 10_000)

        tapUntil("Balanced", "balanced written") { options.isFile && "renderDistance:8" in options.readText() }
        device.waitForIdle()
        shot("locked-balanced-top")
        scrollToRenderDistance()
        shot("locked-balanced-options")
        val fixed = options.readText()
        settle()
        val l = sliderBounds()
        device.swipe(l.left + l.width() / 2, l.centerY(), l.right - 4, l.centerY(), 20)
        Thread.sleep(1_500)
        assertEquals("a drag on the locked slider must not write", fixed, options.readText())
        clearNodeCache()
        assertTrue("a drag on the locked slider must not turn the tab", (device.findObject(By.desc("Render distance"))?.visibleBounds?.width() ?: 0) > 0)

        scrollBack()
        tapUntil("Custom", "custom picked") { runBlocking { graph.instances().get(instance.id)!!.settings.gameSettingsCustom } }
        device.waitForIdle()
        scrollToRenderDistance()
        val before = options.readText()
        val renderLine = { text: String -> text.lines().firstOrNull { it.startsWith("renderDistance:") } }
        retry("render distance changed") {
            settle()
            val b = sliderBounds()
            device.swipe(b.left + b.width() / 2, b.centerY(), b.right - 4, b.centerY(), 20)
            awaitTrue { renderLine(options.readText()) != renderLine(before) }
        }
        val after = options.readText()
        val written = after.lines().first { it.startsWith("renderDistance:") }.substringAfter(':').toInt()
        assertTrue("render distance $written should be near the slider's end", written >= 30)
        clearNodeCache()
        assertNotNull("the row shows the new value", device.wait(Until.findObject(By.text("$written chunks")), 5_000))
        device.waitForIdle()
        shot("unlocked-custom-options")
        assertEquals("only the render distance line changes", before.lines().toSet() - after.lines().toSet(), setOf("renderDistance:8"))
        scrollBack()
        shot("unlocked-custom-top")
    }

    private fun scrollToRenderDistance() {
        repeat(20) {
            val bounds = runCatching { sliderBounds() }.getOrNull()
            if (bounds != null && bounds.centerY() < device.displayHeight * 7 / 10) return
            device.swipe(device.displayWidth / 2, device.displayHeight * 11 / 20, device.displayWidth / 2, device.displayHeight * 9 / 20, 60)
            device.waitForIdle()
        }
    }

    private fun sliderBounds(): Rect {
        clearNodeCache()
        return checkNotNull(device.findObject(By.desc("Render distance"))) { "no render distance slider" }.visibleBounds
    }

    /** The test's own accessibility cache can keep rows the list has since moved or recycled, so lookups start from fresh nodes. */
    private fun clearNodeCache() {
        if (Build.VERSION.SDK_INT >= 34) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
    }

    /** Swipes start below the tab row: once the header is back, a quarter down the screen is the Settings tab. */
    private fun scrollBack() {
        repeat(10) { device.swipe(device.displayWidth / 2, device.displayHeight * 2 / 5, device.displayWidth / 2, device.displayHeight * 4 / 5, 12) }
        device.waitForIdle()
        Thread.sleep(500)
    }

    /** Lets a fling or the tab pager come to rest: a touch on a list that is still moving only stops it. */
    private fun settle() {
        device.waitForIdle()
        Thread.sleep(1_000)
    }

    private fun awaitTrue(timeoutMs: Long = 4_000, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(200) }
        return false
    }

    /** Repeats [attempt] when its touch was taken by a list or pager that was still moving. */
    private fun retry(what: String, attempt: () -> Boolean) {
        repeat(3) { if (attempt()) return }
        throw AssertionError("timed out: $what")
    }

    private fun tapUntil(text: String, what: String, done: () -> Boolean) = retry(what) {
        settle()
        tap(text, 10_000)
        awaitTrue(check = done)
    }

    /** The tab row sits above the tab's content, which can hold a row with the same text. */
    private fun tapTab(text: String, timeoutMs: Long) {
        assertNotNull("no '$text'", device.wait(Until.findObject(By.text(text)), timeoutMs))
        device.findObjects(By.text(text)).minBy { it.visibleBounds.top }.click()
    }

    /** A row found a moment ago can be recomposed away by the click, so it is looked up again. */
    private fun tap(text: String, timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            clearNodeCache()
            val node = device.wait(Until.findObject(By.text(text)), (end - System.currentTimeMillis()).coerceAtLeast(1))
            assertNotNull("no '$text'", node)
            try {
                node.click()
                return
            } catch (e: StaleObjectException) {
                if (System.currentTimeMillis() > end) throw e
            }
        }
    }

    private fun shot(name: String) {
        device.takeScreenshot(File(shots, "$name.png"))
    }
}
