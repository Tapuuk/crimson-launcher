package com.phonelauncher.app

import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.instance.packs.ShaderConfig
import com.phonelauncher.app.ui.instance.packs.ShaderLoader
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Fabric 1.20.1 with Iris and Sodium from the shader page's offer, two shader packs from Browse, switched on the page and run once. */
@RunWith(AndroidJUnit4::class)
class ShaderPacksLiveTest {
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
        runBlocking { if (::instance.isInitialized && graph.launcher().state.value !is LaunchState.Idle) live.stop(instance) }
        scenario?.close()
    }

    private lateinit var instance: com.phonelauncher.core.model.Instance

    @Test
    fun irisRunsThePackEnabledOnTheShaderPage() {
        instance = runBlocking { live.installed(INSTANCE, "1.20.1", Loader.FABRIC) }
        val game = graph.paths().gameDir(instance.id)
        val dir = File(game, "shaderpacks")
        dir.deleteRecursively()
        File(game, "config/iris.properties").delete()
        File(game, "logs/latest.log").delete()
        File(game, "mods").listFiles().orEmpty().filter { it.name.startsWith("iris") || it.name.startsWith("sodium") }.forEach { it.delete() }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(INSTANCE)).performClick()
        waitFor(hasText("Shader packs") and hasClickAction()).performClick()
        val irisOn = hasText("Shaders run with Iris")
        if (compose.onAllNodes(irisOn).fetchSemanticsNodes().isEmpty()) {
            waitFor(hasText("Iris", substring = true) and hasText("Install", substring = true) and hasClickAction(), 60_000).performClick()
            waitFor(irisOn, 300_000)
        }
        shot("s1-iris-installed")
        Log.i(TAG, "mods: ${File(game, "mods").list().orEmpty().sorted()}")

        waitFor((hasContentDescription("Download") or hasText("Download")) and hasClickAction()).performClick()
        waitFor(hasText("Download shader packs"))
        val select = hasContentDescription("Select ", substring = true)
        until(60_000) { compose.onAllNodes(select).fetchSemanticsNodes().size >= 2 }
        repeat(2) { compose.onAllNodes(select).onFirst().performClick() }
        waitFor(hasText("Review") and hasClickAction()).performClick()
        waitFor(hasText("Download") and hasClickAction(), 60_000)
        compose.onAllNodes(hasText("Download") and hasClickAction()).onFirst().performClick()
        until(300_000) { dir.listFiles().orEmpty().count { it.name.endsWith(".zip") } >= 2 }
        val zips = dir.list().orEmpty().filter { it.endsWith(".zip") }.sorted()
        Log.i(TAG, "shaderpacks: $zips")
        until(30_000) {
            if (compose.onAllNodes(irisOn).fetchSemanticsNodes().isEmpty()) Espresso.pressBack()
            compose.onAllNodes(irisOn).fetchSemanticsNodes().isNotEmpty()
        }

        val switch = hasContentDescription("Enable or disable ", substring = true)
        until(30_000) { compose.onAllNodes(switch).fetchSemanticsNodes().size == 2 }
        shot("s2-downloaded")
        assertEquals("downloaded packs Iris doesn't run show off", 2, compose.onAllNodes(switch and isOff()).fetchSemanticsNodes().size)
        assertNull(ShaderConfig.active(game, ShaderLoader.IRIS))

        compose.onAllNodes(switch)[0].performClick()
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) != null }
        val first = ShaderConfig.active(game, ShaderLoader.IRIS)
        Log.i(TAG, "first switch -> ${iris(game)}")
        assertTrue(first in zips)
        until(10_000) { compose.onAllNodes(switch and isOn()).fetchSemanticsNodes().size == 1 }
        shot("s3-first-on")

        compose.onAllNodes(switch)[1].performClick()
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS).let { it != null && it != first } }
        val second = ShaderConfig.active(game, ShaderLoader.IRIS)
        Log.i(TAG, "second switch -> ${iris(game)}")
        assertEquals(zips.toSet(), setOf(first, second))
        until(10_000) { compose.onAllNodes(switch and isOn()).fetchSemanticsNodes().size == 1 }
        shot("s4-swapped")

        compose.onAllNodes(switch and isOn()).onFirst().performClick()
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) == null }
        Log.i(TAG, "disabled -> ${iris(game)}")
        assertEquals("false", props(game).getProperty("enableShaders"))
        until(10_000) { compose.onAllNodes(switch and isOff()).fetchSemanticsNodes().size == 2 }
        shot("s5-disabled")

        compose.onAllNodes(switch)[0].performClick()
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) == first }
        Log.i(TAG, "re-enabled -> ${iris(game)}")
        scenario?.close()
        scenario = null

        val log = File(game, "logs/latest.log")
        val line = runBlocking {
            val launcher = graph.launcher()
            launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
            launcher.play(instance.id)
            withTimeout(LivePlay.FIRST_FRAME_MS + LivePlay.TITLE_MS) {
                var found: String? = null
                while (found == null) {
                    val text = if (log.isFile) log.readText() else ""
                    found = text.lineSequence().firstOrNull { "Using shaderpack" in it || "shaderpack could not be loaded" in it }
                    if (found != null) break
                    assertTrue("the game ended before Iris loaded a pack: ${launcher.state.value}\n${text.takeLast(3000)}", !launcher.state.value.ended())
                    PageSizeNotice.dismiss()
                    delay(1_000)
                }
                found
            }
        }
        Log.i(TAG, "iris: $line")
        shot("s6-in-game")
        assertTrue("$line", line!!.endsWith("Using shaderpack: $first"))
        runBlocking { live.stop(instance) }
    }

    private fun props(game: File) = java.util.Properties().apply { File(game, "config/iris.properties").inputStream().use(::load) }

    private fun iris(game: File) = File(game, "config/iris.properties").readText().lines().filter { it.startsWith("shaderPack") || it.startsWith("enableShaders") }

    private fun shot(name: String) = runBlocking { live.shot(name) }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("s-timeout")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "ShaderPacksLiveTest"
        const val INSTANCE = "Fabric 1.20.1 shaders"
    }
}
