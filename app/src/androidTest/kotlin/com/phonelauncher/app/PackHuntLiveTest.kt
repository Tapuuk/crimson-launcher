package com.phonelauncher.app

import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.instance.packs.ShaderConfig
import com.phonelauncher.app.ui.instance.packs.ShaderLoader
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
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
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs with names the game escapes, an options.txt with CRLF and a comment, and a shader pack changed to another
 * version, through the pages and then the game. Runs after [ShaderPacksLiveTest] set up its Iris instance.
 */
@RunWith(AndroidJUnit4::class)
class PackHuntLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private var scenario: ActivityScenario<MainActivity>? = null
    private var instance: Instance? = null

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun tearDown() {
        runBlocking { instance?.let { if (graph.launcher().state.value !is LaunchState.Idle) live.stop(it) } }
        scenario?.close()
    }

    @Test
    fun irisChangeVersionThenUnicodePacksAndACrlfOptionsTxtInTheGame() {
        val inst = runBlocking { live.installed(IRIS_INSTANCE, "1.20.1", Loader.FABRIC) }.also { instance = it }
        val game = graph.paths().gameDir(inst.id)
        val shaders = File(game, "shaderpacks")
        shaders.listFiles().orEmpty().filter { it.name != it.name.filter { c -> c.code < 128 } }.forEach { it.deleteRecursively() }
        val downloaded = shaders.list().orEmpty().filter { it.endsWith(".zip") }.sorted()
        assumeTrue("ShaderPacksLiveTest downloads the packs first: $downloaded", downloaded.isNotEmpty())
        val rp = File(game, "resourcepacks").apply { deleteRecursively(); mkdirs() }
        resourcePack(File(rp, RESOURCE_PACK), "UTF-8")
        resourcePack(File(rp, "Legacy names.zip"), "Cp866", extra = "текстуры/камень.png")
        File(game, "options.txt").writeText("version:3465\r\n# kept by hand\r\nlang:en_us\r\nresourcePacks:[\"vanilla\"]\r\nguiScale:2\r\n")
        File(game, "logs/latest.log").delete()

        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(IRIS_INSTANCE)).performClick()
        waitFor(hasText("Resource packs") and hasClickAction()).performClick()
        waitFor(hasText("Legacy names"))
        shot("h1-resource-packs")
        switchOf(RESOURCE_PACK.removeSuffix(".zip")).performClick()
        until(10_000) { RESOURCE_PACK in File(game, "options.txt").readText() }
        val options = File(game, "options.txt").readText()
        Log.i(TAG, "options.txt after enabling: ${options.replace("\r", "\\r").replace("\n", "\\n")}")
        assertEquals(
            "version:3465\r\n# kept by hand\r\nlang:en_us\r\nresourcePacks:[\"vanilla\",\"file/$RESOURCE_PACK\"]\r\nguiScale:2\r\n",
            options,
        )
        Espresso.pressBack()

        waitFor(hasText("Shader packs") and hasClickAction()).performClick()
        waitFor(hasText("Shaders run with Iris"))
        val original = downloaded.first()
        switchOf(original.removeSuffix(".zip")).let { if (ShaderConfig.active(game, ShaderLoader.IRIS) != original) it.performClick() }
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) == original }

        waitFor(hasText(original.removeSuffix(".zip"))).performTouchInput { longClick() }
        waitFor(hasContentDescription("More options") and hasClickAction()).performClick()
        waitFor(hasText("Change version") and hasClickAction()).performClick()
        val version = Regex("""r5(\.\d+)+""")
        val other = hasClickAction() and SemanticsMatcher("a version row") { node ->
            node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }
                ?.map { it.text }?.let { texts -> texts.isNotEmpty() && texts.all(version::matches) } == true
        }
        until(60_000) { compose.onAllNodes(other).fetchSemanticsNodes().isNotEmpty() }
        shot("h2-versions")
        compose.onAllNodes(other).onFirst().performClick()
        until(300_000) { shaders.list().orEmpty().none { it == original } }
        val changed = shaders.list().orEmpty().filter { it.endsWith(".zip") && it !in downloaded }
        Log.i(TAG, "changed $original -> $changed; iris: ${irisLines(game)}")
        assertEquals(1, changed.size)
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) == changed.single() }
        until(10_000) { compose.onAllNodes(switchMatcher(changed.single().removeSuffix(".zip")) and isOn()).fetchSemanticsNodes().isNotEmpty() }
        shot("h3-changed")

        File(shaders, changed.single()).copyTo(File(shaders, SHADER_PACK), overwrite = true)
        Espresso.pressBack()
        waitFor(hasText("Shader packs") and hasClickAction()).performClick()
        switchOf(SHADER_PACK.removeSuffix(".zip")).performClick()
        until(10_000) { ShaderConfig.active(game, ShaderLoader.IRIS) == SHADER_PACK }
        Log.i(TAG, "iris after the unicode pack: ${irisLines(game)}")
        shot("h4-unicode-shader")
        scenario?.close()
        scenario = null

        val log = File(game, "logs/latest.log")
        val lines = runBlocking {
            val launcher = graph.launcher()
            launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
            launcher.play(inst.id)
            withTimeout(LivePlay.FIRST_FRAME_MS + LivePlay.TITLE_MS) {
                var found: Pair<String, String>? = null
                while (found == null) {
                    val text = if (log.isFile) log.readText() else ""
                    val shader = text.lineSequence().firstOrNull { "Using shaderpack" in it || "shaderpack could not be loaded" in it }
                    val packs = text.lineSequence().firstOrNull { "Reloading ResourceManager" in it }
                    if (shader != null && packs != null) found = shader to packs else {
                        assertTrue("the game ended: ${launcher.state.value}\n${text.takeLast(3000)}", !launcher.state.value.ended())
                        PageSizeNotice.dismiss()
                        delay(1_000)
                    }
                }
                found
            }
        }
        Log.i(TAG, "iris: ${lines.first}")
        Log.i(TAG, "packs: ${lines.second}")
        runBlocking { delay(15_000) }
        shot("h5-in-game")
        Log.i(TAG, "options.txt in the game: ${File(game, "options.txt").readText().lines().filter { "esourcePacks" in it }}")
        runBlocking { live.stop(inst) }
        Log.i(TAG, "options.txt after the game: ${File(game, "options.txt").readText().lines().filter { "esourcePacks" in it }}")
        assertTrue(lines.first, lines.first.endsWith("Using shaderpack: $SHADER_PACK"))
        assertTrue(lines.second, "file/$RESOURCE_PACK" in lines.second)

        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(IRIS_INSTANCE)).performClick()
        waitFor(hasText("Resource packs") and hasClickAction()).performClick()
        waitFor(hasText("Legacy names"))
        until(10_000) { compose.onAllNodes(switchMatcher(RESOURCE_PACK.removeSuffix(".zip")) and isOn()).fetchSemanticsNodes().isNotEmpty() }
        shot("h6-after-the-game")
    }

    @Test
    fun oculusRunsAUnicodePackOnForge() {
        val source = runBlocking { live.installed(IRIS_INSTANCE, "1.20.1", Loader.FABRIC) }
        val pack = File(graph.paths().gameDir(source.id), "shaderpacks").listFiles().orEmpty()
            .filter { it.name.endsWith(".zip") && it.name.all { c -> c.code < 128 } }.minByOrNull { it.name }
        assumeTrue("ShaderPacksLiveTest downloads the packs first", pack != null)
        val inst = runBlocking { live.installed(OCULUS_INSTANCE, "1.20.1", Loader.FORGE) }.also { instance = it }
        val game = graph.paths().gameDir(inst.id)
        val shaders = File(game, "shaderpacks").apply { mkdirs() }
        pack!!.copyTo(File(shaders, SHADER_PACK), overwrite = true)
        File(game, "logs/latest.log").delete()

        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(OCULUS_INSTANCE)).performClick()
        waitFor(hasText("Shader packs") and hasClickAction()).performClick()
        val on = hasText("Shaders run with Oculus")
        if (compose.onAllNodes(on).fetchSemanticsNodes().isEmpty()) {
            waitFor(hasText("Oculus", substring = true) and hasText("Install", substring = true) and hasClickAction(), 60_000).performClick()
            waitFor(on, 300_000)
        }
        Log.i(TAG, "mods: ${File(game, "mods").list().orEmpty().sorted()}")
        switchOf(SHADER_PACK.removeSuffix(".zip")).let { if (ShaderConfig.active(game, ShaderLoader.OCULUS) != SHADER_PACK) it.performClick() }
        until(10_000) { ShaderConfig.active(game, ShaderLoader.OCULUS) == SHADER_PACK }
        Log.i(TAG, "oculus.properties: ${File(game, "config/oculus.properties").readText().lines()}")
        shot("o1-oculus")
        scenario?.close()
        scenario = null

        val log = File(game, "logs/latest.log")
        val line = runBlocking {
            val launcher = graph.launcher()
            launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
            launcher.play(inst.id)
            withTimeout(LivePlay.FIRST_FRAME_MS + LivePlay.TITLE_MS) {
                var found: String? = null
                while (found == null) {
                    val text = if (log.isFile) log.readText() else ""
                    found = text.lineSequence().firstOrNull { "Using shaderpack" in it || "shaderpack could not be loaded" in it }
                    if (found != null) break
                    assertTrue("the game ended: ${launcher.state.value}\n${text.takeLast(3000)}", !launcher.state.value.ended())
                    PageSizeNotice.dismiss()
                    delay(1_000)
                }
                found
            }
        }
        Log.i(TAG, "oculus: $line")
        shot("o2-in-game")
        runBlocking { live.stop(inst) }
        assertTrue("$line", line!!.endsWith("Using shaderpack: $SHADER_PACK"))
    }

    private fun resourcePack(f: File, charset: String, extra: String? = null) {
        ZipOutputStream(f.outputStream(), Charset.forName(charset)).use { z ->
            z.putNextEntry(ZipEntry("pack.mcmeta"))
            z.write("""{"pack":{"pack_format":15,"description":"§aтест ✓"}}""".toByteArray())
            z.closeEntry()
            if (extra != null) {
                z.putNextEntry(ZipEntry(extra))
                z.closeEntry()
            }
        }
    }

    private fun irisLines(game: File) = File(game, "config/iris.properties").readText().lines().filter { it.startsWith("shaderPack") || it.startsWith("enableShaders") }

    private fun switchMatcher(name: String) = hasContentDescription("Enable or disable $name")

    private fun switchOf(name: String) = waitFor(switchMatcher(name))

    private fun shot(name: String) = runBlocking { live.shot(name) }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("h-timeout")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "PackHuntLiveTest"
        const val IRIS_INSTANCE = "Fabric 1.20.1 shaders"
        const val OCULUS_INSTANCE = "Forge 1.20.1 shaders"
        const val SHADER_PACK = "Солнце & Луна=1.zip"
        const val RESOURCE_PACK = "Пак ✓ «тест» & co=2.zip"
    }
}
