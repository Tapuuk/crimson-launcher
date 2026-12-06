package com.phonelauncher.app

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.ui.instance.packs.Pack
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Pack updates on the device: a resource pack through its page. */
@RunWith(AndroidJUnit4::class)
class PackUpdatesLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun tearDown() {
        scenario?.close()
    }

    @Test
    fun anOlderFreshAnimationsUpdatesFromItsPageAndStaysActive() {
        val inst = runBlocking { live.installed(INSTANCE, "1.20.1", Loader.FABRIC) }
        val game = graph.paths().gameDir(inst.id)
        val dir = File(game, "resourcepacks").apply { listFiles().orEmpty().filter { it.name.startsWith("FreshAnimations") }.forEach { it.delete() } }
        val (old, newest) = runBlocking {
            val versions = graph.mods().versions("fresh-animations", inst, ProjectType.RESOURCEPACK)
            Log.i(TAG, "fresh-animations: ${versions.map { it.version }}")
            assumeTrue(versions.size >= 2)
            versions[1] to versions[0]
        }
        val installer = graph.modInstaller()
        val oldName = runBlocking { installer.install(installer.fetch(old), old, inst, null, true).fileName }
        val options = File(game, "options.txt")
        val kept = options.takeIf { it.isFile }?.readText()
        options.writeText("version:3465\nresourcePacks:[\"vanilla\",\"file/$oldName\"]\nlang:en_us\n")
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            openPage("Resource packs")
            waitFor(hasText(old.version!!, substring = true))
            waitFor(hasContentDescription("Check for updates") and hasClickAction()).performClick()
            waitFor(hasText("Update all") and hasClickAction(), 60_000)
            val checked = hasText("1 update")
            until(10_000) { compose.onAllNodes(checked).fetchSemanticsNodes().size >= 2 }
            shot("p1-update-found")
            val tapped = SystemClock.uptimeMillis()
            compose.onAllNodes(hasText("Update all") and hasClickAction()).onFirst().performClick()
            waitFor(hasText("Updated 1 pack."), 120_000)
            Log.i(TAG, "Updated 1 pack. after ${SystemClock.uptimeMillis() - tapped} ms")
            assertEquals("the check's snackbar is gone", 0, compose.onAllNodes(checked).fetchSemanticsNodes().size)
            waitFor(hasText("${newest.version} · Modrinth", substring = true), 30_000)
            shot("p2-updated")
            val newName = newest.fileName!!
            assertFalse(File(dir, oldName).exists())
            assertTrue(File(dir, newName).isFile)
            assertTrue(options.readText(), "\"file/$newName\"" in options.readText())
        } finally {
            if (kept != null) options.writeText(kept) else options.delete()
            dir.listFiles().orEmpty().filter { it.name.startsWith("FreshAnimations") }.forEach { it.delete() }
        }
    }

    private fun openPage(page: String) {
        val entry = hasText(page) and hasClickAction()
        waitFor(hasText(INSTANCE))
        until(20_000) {
            val card = compose.onAllNodes(hasText(INSTANCE) and hasClickAction())
            if (compose.onAllNodes(entry).fetchSemanticsNodes().isEmpty() && card.fetchSemanticsNodes().isNotEmpty()) card.onFirst().performClick()
            compose.waitForIdle()
            compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(entry).onFirst().performClick()
    }

    private fun shot(name: String) = runBlocking { live.shot(name) }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("p-timeout")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "PackUpdatesLiveTest"
        const val INSTANCE = "Fabric 1.20.1 shaders"
    }
}
