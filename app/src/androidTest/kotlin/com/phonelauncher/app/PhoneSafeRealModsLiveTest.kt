package com.phonelauncher.app

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.instance.PhoneSafeActions
import com.phonelauncher.app.ui.instance.PhoneSafeNotice
import com.phonelauncher.app.ui.instance.PhoneSafeSection
import com.phonelauncher.app.ui.instance.phoneSafeSettings
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.security.MessageDigest

/** Live: phone-safe mode against real crashing mod sets on Fabric 1.20.1. Each test is run on its own. */
@RunWith(AndroidJUnit4::class)
class PhoneSafeRealModsLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private val mods = graph.modInstaller()
    private val store = graph.phoneSafeStore()
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
    private lateinit var instance: Instance

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        instance = live.installed(INSTANCE, "1.20.1", Loader.FABRIC)
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
        store.forInstance(instance.id).forEach { store.delete(instance.id, it.kind, it.key) }
        graph.launcher().firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
    }

    @Test
    fun aModMissingItsLibrariesIsNotDisabled() = runBlocking<Unit> {
        download(REI)
        val launcher = graph.launcher()
        launcher.play(instance.id)
        val first = withTimeout(LivePlay.FIRST_FRAME_MS + 60_000) { launcher.state.first { it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended() } }
        log("missing libraries, first", first)
        delay(45_000)
        live.shot("phonesafe-rei")
        log("missing libraries, 45 s later", launcher.state.value)
        assertTrue("REI must stay on", mods.installed(instance).single { it.fileName == REI.file }.enabled)
        assertTrue(off().isEmpty())
        if (launcher.state.value is LaunchState.Playing) live.stop(instance)
    }

    @Test
    fun aModMissingFabricApiOffersToInstallItAndIsNotDisabled() = runBlocking<Unit> {
        download(PHYSICS)
        val end = playToEnd()
        log("physics mod without Fabric API", end)
        assertTrue("expected a crash: $end", end is LaunchState.Crashed)
        val d = graph.doctor().analyze(File((end as LaunchState.Crashed).sessionDir))
        Log.i(TAG, "diagnosis ${d.signatureId}: fixes ${d.fixes}, culprits ${d.culprits.map { it.fileName }}, suggested ${d.suggested.map { it.fileName }}")
        assertTrue(d.fixes.toString(), d.fixes.first() is Fix.InstallMod)
        assertTrue(mods.installed(instance).single().enabled)
        assertTrue(store.forInstance(instance.id).isEmpty())
    }

    @Test
    fun aModWithDesktopOnlyNativeCode() = runBlocking<Unit> {
        download(FABRIC_API)
        download(PHYSICS)
        val end = playToEnd()
        log("physics mod", end)
        if (end is LaunchState.Crashed) {
            val d = graph.doctor().analyze(File(end.sessionDir))
            Log.i(TAG, "diagnosis ${d.signatureId}: suspect ${d.suspect}, fixes ${d.fixes}, culprits ${d.culprits.map { it.fileName }}, suggested ${d.suggested.map { it.fileName }}")
        }
        if (end is LaunchState.Playing) {
            live.shot("phonesafe-physics-game")
            live.stop(instance)
        }
        notice("phonesafe-physics")
    }

    @Test
    fun aCrashAfterTheFirstFrameDisablesNothing() = runBlocking<Unit> {
        asset("crashlate-1.0.0.jar", "crashlate")
        val launcher = graph.launcher()
        launcher.play(instance.id)
        val first = withTimeout(LivePlay.FIRST_FRAME_MS + 60_000) { launcher.state.first { it is LaunchState.Playing || it.ended() } }
        assertTrue("no first frame: $first", first is LaunchState.Playing)
        val end = withTimeout(LivePlay.TITLE_MS) { launcher.state.first { it.ended() || it is LaunchState.Idle } }
        log("late crash", end)
        assertTrue("expected a crash: $end", end is LaunchState.Crashed)
        assertTrue("crashlate must stay on", mods.installed(instance).single { it.fileName == "crashlate-1.0.0.jar" }.enabled)
        assertTrue(off().isEmpty())
        Log.i(TAG, "suggested after the late crash: ${store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.SUGGESTED }.map { it.key }}")
    }

    @Test
    fun atMostFiveModsAreDisabledUntilThePlayerSeesTheNotice() = runBlocking<Unit> {
        val caps = (1..6).map { "capcrash$it" }
        caps.forEach { asset("$it-1.0.0.jar", it) }

        // Each crash names one mod, and a Play disables in at most three rounds.
        val first = playToEnd()
        log("cap, first Play", first)
        assertTrue(first is LaunchState.Crashed)
        assertEquals(listOf("capcrash1", "capcrash2", "capcrash3"), off().map { it.key }.sorted())
        assertTrue(off().none { it.seen })
        assertEquals(listOf("capcrash4"), suggested())

        val second = playToEnd()
        log("cap, second Play", second)
        assertTrue(second is LaunchState.Crashed)
        assertEquals(5, off().size)
        assertEquals(listOf("capcrash6"), suggested())

        val third = playToEnd()
        log("cap, third Play", third)
        assertTrue(third is LaunchState.Crashed)
        assertEquals("nothing more is disabled before the notice is seen", 5, off().size)
        assertEquals(listOf("capcrash6-1.0.0.jar"), mods.installed(instance).filter { it.enabled }.map { it.fileName })

        graph.phoneSafe().dismiss(instance.id)
        val fourth = playToEnd()
        log("cap, after the notice", fourth)
        assertTrue("the game should start with all six off: $fourth", fourth is LaunchState.Playing)
        assertEquals(6, off().size)
        live.stop(instance)

        val undone = off().first { it.key == "capcrash1" }
        graph.phoneSafe().undo(instance, undone.key)
        assertTrue(mods.installed(instance).single { it.fileName == "capcrash1-1.0.0.jar" }.enabled)
        assertTrue(off().none { it.key == "capcrash1" })
        assertTrue(store.forInstance(instance.id).any { it.kind == PhoneSafeKind.KEEP && it.key == "capcrash1" })
        notice("phonesafe-cap")
    }

    private suspend fun playToEnd(): LaunchState {
        val launcher = graph.launcher()
        val before = launcher.state.value
        launcher.play(instance.id)
        val end = withTimeout(4 * (LivePlay.FIRST_FRAME_MS + 60_000)) {
            launcher.state.first { it != before && (it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended()) }
        }
        val settled = if (end is LaunchState.Playing) titleOrEnd() else end
        Log.i(TAG, "mods now: ${mods.installed(instance).map { "${it.fileName}=${it.enabled}" }}")
        return settled
    }

    /** Playing only says the game started: waits for the title screen, or for the game to end first. */
    private suspend fun titleOrEnd(): LaunchState {
        val launcher = graph.launcher()
        val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
        fun titled(state: LaunchState) = state is LaunchState.Playing && log.isFile && LivePlay.TITLE_LINE in log.readText()
        return withTimeout(LivePlay.TITLE_MS) {
            var state = launcher.state.value
            while ((state is LaunchState.Playing || state is LaunchState.Working) && !titled(state)) {
                PageSizeNotice.dismiss()
                delay(1_000)
                state = launcher.state.value
            }
            state
        }
    }

    private suspend fun suggested(): List<String> =
        store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.SUGGESTED }.map { it.key }.sorted()

    private suspend fun off(): List<PhoneSafeEntry> = store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.OFF }

    private suspend fun log(what: String, end: LaunchState) {
        Log.i(TAG, "$what: $end; entries ${store.forInstance(instance.id).map { "${it.kind} ${it.key} ${it.cause} seen=${it.seen} ${it.line?.take(120)}" }}")
    }

    private suspend fun notice(shot: String) {
        val entries = store.forInstance(instance.id)
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        host.onActivity {
            it.setContent {
                LauncherTheme(themeMode = ThemeMode.DARK) {
                    Surface {
                        val actions = PhoneSafeActions({}, {}, {}, {})
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            item { PhoneSafeNotice(entries, null, actions, Modifier.padding(bottom = 16.dp)) }
                            phoneSafeSettings(true, null, actions)
                            item { PhoneSafeSection(entries, true, null, actions) }
                        }
                    }
                }
            }
        }
        compose.waitUntil(30_000) { compose.onAllNodes(hasText("Phone-safe mode")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        live.save(shot, compose.onRoot().captureToImage().asAndroidBitmap())
        host.close()
    }

    private suspend fun asset(file: String, id: String) {
        val cached = File(live.context.cacheDir, file)
        testAssets.open("phonesafe/$file").use { input -> cached.outputStream().use { input.copyTo(it) } }
        mods.install(cached, ModMetadata(ModSource.LOCAL, modId = id, name = id, version = "1.0.0", sha1 = sha1(cached)), instance)
    }

    private suspend fun download(mod: Remote) {
        val cached = File(live.context.cacheDir, mod.file)
        if (!cached.isFile || sha1(cached) != mod.sha1) URL(mod.url).openStream().use { input -> cached.outputStream().use { input.copyTo(it) } }
        assertEquals("sha1 of ${mod.file}", mod.sha1, sha1(cached))
        mods.install(cached, ModMetadata(ModSource.LOCAL, modId = mod.id, name = mod.id, version = mod.version, sha1 = mod.sha1), instance)
    }

    private fun sha1(file: File): String =
        MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private class Remote(val id: String, val version: String, val file: String, val url: String, val sha1: String)

    private companion object {
        const val TAG = "PhoneSafeRealMods"
        const val INSTANCE = "Fabric 1.20.1 phone-safe"
        val REI = Remote(
            "roughlyenoughitems", "12.1.785", "RoughlyEnoughItems-12.1.785-fabric.jar",
            "https://cdn.modrinth.com/data/nfn13YXA/versions/nYcMSS03/RoughlyEnoughItems-12.1.785-fabric.jar",
            "2423e7bbc26384e0f927ab81b513787b2d06b52e",
        )
        val FABRIC_API = Remote(
            "fabric-api", "0.92.12+1.20.1", "fabric-api-0.92.12+1.20.1.jar",
            "https://cdn.modrinth.com/data/P7dR8mSH/versions/rvI2dfzR/fabric-api-0.92.12%2B1.20.1.jar",
            "3e9cdd3e2f827ca9a259df9eb8e31949437b6bd4",
        )
        val PHYSICS = Remote(
            "physicsmod", "3.0.20", "physics-mod-3.0.20-mc-1.20.1-fabric.jar",
            "https://cdn.modrinth.com/data/Xy8aRQKS/versions/4SfnWAub/physics-mod-3.0.20-mc-1.20.1-fabric.jar",
            "b5853ec5dc5a793ca91602a805f84ac36fecbc8b",
        )
    }
}
