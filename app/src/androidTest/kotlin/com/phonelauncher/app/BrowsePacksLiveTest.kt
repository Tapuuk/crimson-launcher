package com.phonelauncher.app

import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Drives the real app against Modrinth: a batch of shader packs, and a modpack picked from Home's Add instance menu. */
@RunWith(AndroidJUnit4::class)
class BrowsePacksLiveTest {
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
        graph.installWork().cancelModpack()
        scenario?.close()
    }

    @Test
    fun queuedShaderPacksInstallIntoShaderpacks() {
        val instance = runBlocking { packsInstance() }
        val dir = File(graph.paths().gameDir(instance.id), "shaderpacks")
        dir.deleteRecursively()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(INSTANCE)).performClick()
        waitFor(hasText("Shader packs") and hasClickAction()).performClick()
        waitFor((hasContentDescription("Download") or hasText("Download")) and hasClickAction()).performClick()
        waitFor(hasText("Download shader packs"))
        val select = hasContentDescription("Select ", substring = true)
        until(60_000) { compose.onAllNodes(select).fetchSemanticsNodes().size >= 3 }
        shot("u3-browse-shaders")

        repeat(3) { compose.onAllNodes(select).onFirst().performClick() }
        waitFor(hasText("3 selected"))
        shot("u3-selection-bar")
        waitFor(hasText("Review") and hasClickAction()).performClick()
        waitFor(hasText("Download") and hasClickAction(), 60_000)
        shot("u3-review-sheet")
        compose.onAllNodes(hasText("Download") and hasClickAction()).onFirst().performClick()
        until(180_000) { dir.listFiles().orEmpty().count { it.name.endsWith(".zip") } >= 3 }
        shot("u3-batch-done")
        val files = dir.listFiles().orEmpty().map { it.name }
        Log.i(TAG, "shaderpacks: $files")
        assertEquals(3, files.count { it.endsWith(".zip") })
        assertTrue(File(graph.paths().gameDir(instance.id), "mods").listFiles().orEmpty().none { it.name.endsWith(".zip") })
    }

    @Test
    fun aModpackPickedFromTheAddInstanceMenuInstallsAsAnInstance() {
        val before = runBlocking { packsInstance(); graph.instances().instances().first().map { it.id }.toSet() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasContentDescription("Add instance") and hasClickAction()).performClick()
        waitFor(hasText("Modrinth") and hasClickAction()).performClick()
        waitFor(hasText("Search Modrinth")).performClick()
        waitFor(hasSetTextAction()).performTextInput(PACK_QUERY)
        waitFor(hasText(PACK) and hasClickAction(), 30_000)
        shot("u3-modpack-search")
        compose.onAllNodes(hasText(PACK) and hasClickAction()).onFirst().performClick()
        waitFor(hasText("Versions"), 30_000)
        shot("u3-modpack-page")
        waitFor(hasText("Install") and hasClickAction(), 30_000).performClick()
        waitFor(hasText("Install", substring = true) and hasText("mod", substring = true) and hasClickAction(), 240_000)
        shot("u3-modpack-review")
        compose.onAllNodes(hasText("Install", substring = true) and hasText("mod", substring = true) and hasClickAction()).onFirst().performClick()
        val created = runBlocking {
            withTimeout(120_000) { graph.instances().instances().first { list -> list.any { it.id !in before } } }.first { it.id !in before }
        }
        shot("u3-modpack-installing")
        Log.i(TAG, "created ${created.name} ${created.minecraftVersion} ${created.loader} from ${created.modpackSource}")
        assertTrue(created.name.contains("Fabulously", ignoreCase = true))
        assertEquals(Loader.FABRIC, created.loader)
    }

    @Test
    fun aModrinthModpacksResourcePacksShowOnInTheirOrder() {
        val before = runBlocking { graph.instances().instances().first().map { it.id }.toSet() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasContentDescription("Add instance") and hasClickAction()).performClick()
        waitFor(hasText("Modrinth") and hasClickAction()).performClick()
        waitFor(hasText("Search Modrinth")).performClick()
        waitFor(hasSetTextAction()).performTextInput(PACK_QUERY)
        waitFor(hasText(PACK) and hasClickAction(), 30_000)
        compose.onAllNodes(hasText(PACK) and hasClickAction()).onFirst().performClick()
        waitFor(hasText("Install") and hasClickAction(), 30_000).performClick()
        waitFor(hasText("Install", substring = true) and hasText("mod", substring = true) and hasClickAction(), 240_000)
        compose.onAllNodes(hasText("Install", substring = true) and hasText("mod", substring = true) and hasClickAction()).onFirst().performClick()
        val created = runBlocking {
            withTimeout(INSTALL_MS) { graph.instances().instances().first { list -> list.any { it.id !in before && it.installed } } }.first { it.id !in before }
        }
        val game = graph.paths().gameDir(created.id)
        val files = File(game, "resourcepacks").list().orEmpty().sorted()
        val defaults = com.phonelauncher.engine.launch.GameDefaults.current(game, "options.txt")?.let { "${it.relativeTo(game)}: " + it.readLines().firstOrNull { l -> l.startsWith("resourcePacks:") } }
        Log.i(TAG, "${created.name}: resourcepacks $files; options.txt ${File(game, "options.txt").isFile}; defaults $defaults")
        assertTrue(files.isNotEmpty())
        scenario?.close()

        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(created.name)).performClick()
        waitFor(hasText("Resource packs") and hasClickAction()).performClick()
        val switch = hasContentDescription("Enable or disable ", substring = true)
        until(30_000) { compose.onAllNodes(switch).fetchSemanticsNodes().size == files.size }
        shot("u3-modpack-resource-packs")
        val shown = compose.onAllNodes(switch).fetchSemanticsNodes().map { n ->
            n.config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].first().removePrefix("Enable or disable ") to
                (n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState) { null } == androidx.compose.ui.state.ToggleableState.On)
        }
        Log.i(TAG, "page: $shown")
        val listed = defaults?.substringAfter(": ")?.let { com.phonelauncher.app.ui.instance.packs.OptionsTxt.enabledPacks(it) }.orEmpty().filter { it in files }
        assertTrue("the modpack's defaults turn packs on: $defaults", listed.isNotEmpty())
        assertEquals("every pack the modpack turns on shows on", listed.size, shown.count { it.second })
        fun key(name: String) = name.removeSuffix(".zip").lowercase().filter { it.isLetterOrDigit() }.take(8)
        assertEquals("highest priority first, as the game lists them", listed.map(::key), shown.filter { it.second }.map { key(it.first) })
    }

    private suspend fun packsInstance() = graph.instances().instances().first().firstOrNull { it.name == INSTANCE }
        ?: graph.instances().create(INSTANCE, "1.21.1", Loader.FABRIC, null)

    private fun shot(name: String) = runBlocking { live.shot(name) }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("u3-timeout")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "BrowsePacksLiveTest"
        const val INSTANCE = "Fabric 1.21.1 packs"
        const val PACK_QUERY = "fabulously optimized"
        const val PACK = "Fabulously Optimized"
        const val INSTALL_MS = 40 * 60_000L
    }
}
