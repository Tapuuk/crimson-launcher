package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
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
        tap("Game", 10_000)

        tap("Balanced", 10_000)
        waitFor("balanced written") { options.isFile && "renderDistance:8" in options.readText() }
        device.waitForIdle()
        shot("locked-balanced-top")
        scrollToRenderDistance()
        shot("locked-balanced-options")
        val fixed = options.readText()
        val l = sliderBounds()
        device.swipe(l.left + l.width() / 2, l.centerY(), l.right - 4, l.centerY(), 20)
        Thread.sleep(1_500)
        assertEquals("a drag on the locked slider must not write", fixed, options.readText())

        scrollBack()
        tap("Custom", 10_000)
        device.waitForIdle()
        scrollToRenderDistance()
        val before = options.readText()
        val b = sliderBounds()
        device.swipe(b.left + b.width() / 2, b.centerY(), b.right - 4, b.centerY(), 20)
        waitFor("render distance changed") { options.readText().lines().firstOrNull { it.startsWith("renderDistance:") } != before.lines().firstOrNull { it.startsWith("renderDistance:") } }
        val after = options.readText()
        val written = after.lines().first { it.startsWith("renderDistance:") }.substringAfter(':').toInt()
        assertTrue("render distance $written should be near the slider's end", written >= 30)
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

    private fun sliderBounds() = checkNotNull(device.findObject(By.desc("Render distance"))) { "no render distance slider" }.visibleBounds

    private fun scrollBack() {
        repeat(10) { device.swipe(device.displayWidth / 2, device.displayHeight / 4, device.displayWidth / 2, device.displayHeight * 3 / 5, 12) }
        device.waitForIdle()
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(200) }
        throw AssertionError("timed out: $what")
    }

    private fun tap(text: String, timeoutMs: Long) {
        val node = device.wait(Until.findObject(By.text(text)), timeoutMs)
        assertNotNull("no '$text'", node)
        node.click()
    }

    private fun shot(name: String) {
        device.takeScreenshot(File(shots, "$name.png"))
    }
}
