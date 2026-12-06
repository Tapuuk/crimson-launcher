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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Every instance tab, scrolled to its end: the last text must end above the floating Play toolbar. Screenshots of each
 * tab at the start and at the end go to files/inset-shots.
 */
@RunWith(AndroidJUnit4::class)
class InstanceTabsInsetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val shots = File(context.filesDir, "inset-shots")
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

    @Test fun theLastItemOfEveryTabScrollsClearOfTheToolbar() = runBlocking {
        val name = "Inset ${System.nanoTime() % 10_000}"
        val instance = graph.instances().create(name, "1.21.1", Loader.FABRIC, "0.16.9", modpackSource = null).copy(installed = true)
        graph.instances().update(instance)
        created += instance.id
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.waitForIdle()
        PageSizeNotice.dismiss()
        tap(name, 20_000)
        val failures = mutableListOf<String>()
        for (tab in listOf("Mods", "Settings", "Game")) {
            tapTab(tab, 10_000)
            device.waitForIdle()
            shot("$tab-start")
            repeat(30) { device.swipe(device.displayWidth / 2, device.displayHeight * 7 / 10, device.displayWidth / 2, device.displayHeight * 3 / 10, 40); device.waitForIdle() }
            device.waitForIdle()
            shot("$tab-end")
            val play = device.findObject(By.descStartsWith("Play "))
            assertNotNull("no Play toolbar on $tab", play)
            val toolbarTop = play.visibleBounds.top
            val texts = device.findObjects(By.textStartsWith("")).mapNotNull { n -> runCatching { n.text to n.visibleBounds }.getOrNull() }
            val lowest = texts.filter { it.first != null && it.second.top < toolbarTop }.maxByOrNull { it.second.bottom }
            if (lowest != null && lowest.second.bottom > toolbarTop) failures += "$tab: '${lowest.first}' ends at ${lowest.second.bottom}, the toolbar starts at $toolbarTop"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The tab row sits above the tab's content, which can hold a row with the same text, such as the Mods row on Mods. */
    private fun tapTab(text: String, timeoutMs: Long) {
        assertNotNull("no '$text'", device.wait(Until.findObject(By.text(text)), timeoutMs))
        device.findObjects(By.text(text)).minBy { it.visibleBounds.top }.click()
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
