package com.phonelauncher.engine

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.install.Lwjgl3ifyJavaTooOldException
import com.phonelauncher.content.install.Lwjgl3ifyProfiles
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.GameLaunchSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Optional

/**
 * A 1.7.10 Forge instance with lwjgl3ify 2 or 3 in mods/ launches from lwjgl3ify's own version JSON on Java 21, and the same
 * instance without it launches as plain Forge on Java 8. Needs the network: `-e liveNetwork true`.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class Lwjgl3ifyLaunchDeviceTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paths = TestPaths(File(ctx.filesDir, "live-game"))
    private val client = liveClient()
    private val io = Dispatchers.IO

    @Before fun requireOptIn() = requireLiveNetwork()

    @Test fun lwjgl3ify3RunsOnJava21() = runBlocking<Unit> {
        val (instance, instances) = install()
        mods(LWJGL3IFY_3, UNIMIXINS)
        val prepared = profiles(instances).prepare(instance)
        assertEquals(21, prepared.javaMajorVersion)
        val profile = LaunchProfileStore(paths, io).load(instance.id)!!
        assertEquals("com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread", profile.mainClass)
        launch(prepared, expectJava = 21)
    }

    @Test fun withoutLwjgl3ifyTheSameInstanceRunsOnJava8() = runBlocking<Unit> {
        val (instance, instances) = install()
        mods()
        val prepared = profiles(instances).prepare(instance)
        assertEquals(8, prepared.javaMajorVersion)
        assertEquals("net.minecraft.launchwrapper.Launch", LaunchProfileStore(paths, io).load(instance.id)!!.mainClass)
        launch(prepared, expectJava = 8)
    }

    @Test fun lwjgl3ify2RunsOnJava21() = runBlocking<Unit> {
        val (instance, instances) = install()
        mods(LWJGL3IFY_2, UNIMIXINS)
        val prepared = profiles(instances).prepare(instance)
        assertEquals(21, prepared.javaMajorVersion)
        assertEquals("com.gtnewhorizons.retrofuturabootstrap.Main", LaunchProfileStore(paths, io).load(instance.id)!!.mainClass)
        launch(prepared, expectJava = 21)
    }

    /** lwjgl3ify 3 opens three SDL windows; they stay the one Android window across pause, resume and a resolution change. */
    @Test fun lwjgl3ify3KeepsOneWindowAcrossPauseResumeAndAResolutionChange() = window(RendererId.MOBILEGLUES)

    @Test fun lwjgl3ify3OnZinkKeepsOneWindowAcrossPauseResumeAndAResolutionChange() {
        assumeTrue("no Vulkan 1.1", ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000))
        window(RendererId.ZINK)
    }

    private fun window(renderer: RendererId) = runBlocking<Unit> {
        val (instance, instances) = install()
        mods(LWJGL3IFY_3, UNIMIXINS)
        val handle = start(profiles(instances).prepare(instance), renderer)
        try {
            val reached = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
                handle.state.first { (it is GameState.Running && it.firstFrameAtNanos != null) || it is GameState.Exited }
            } ?: handle.state.value
            assertTrue("never reached a first frame: $reached", reached is GameState.Running)
            val settle: suspend () -> Unit = {
                if (renderer == RendererId.ZINK) {
                    withTimeoutOrNull(LOAD_TIMEOUT_MS) { while (handle.state.value is GameState.Running && LOADED !in gameLog(handle)) delay(1_000) }
                    withTimeoutOrNull(MENU_WAIT_MS) { while (handle.state.value is GameState.Running) delay(1_000) }
                    assumeFalse(EMULATOR_ZINK_FRAMEBUFFER, FRAMEBUFFER_UNDEFINED in gameLog(handle))
                    handle.frames.drain(LongArray(4096))
                }
            }
            SdlWindowDriver(ctx, paths).check(handle, renderer, minWindows = 3, putsContextsAside = true, settle = settle)
        } finally {
            handle.stop()
            Log.i(TAG, "exit ${withTimeoutOrNull(30_000) { handle.awaitExit() }}")
            dumpLog(handle)
        }
    }

    /** A Java override older than lwjgl3ify 3 needs stops the launch before the game starts. */
    @Test fun lwjgl3ify3RefusesAJava8Override() = runBlocking<Unit> {
        val (instance, _) = install()
        mods(LWJGL3IFY_3, UNIMIXINS)
        val pinned = instance.copy(settings = instance.settings.copy(runtimeOverride = 8))
        val e = runCatching { profiles(TestInstances(pinned)).prepare(pinned) }.exceptionOrNull()
        Log.i(TAG, "Java 8 override: $e")
        assertTrue("prepare gave $e", e is Lwjgl3ifyJavaTooOldException)
    }

    /**
     * FML's loading screen draws from its own thread with the Display's context while the main thread makes
     * lwjgl3ify's hidden shared-context window current, and that window is the Display's own surface here.
     */
    @Test fun forgeSplashOnMobileGlues() = splash(RendererId.MOBILEGLUES)

    @Test fun forgeSplashOnKrypton() = splash(RendererId.GL4ES)

    @Test fun forgeSplashOnZink() {
        assumeTrue("no Vulkan 1.1", ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000))
        splash(RendererId.ZINK)
    }

    private fun splash(renderer: RendererId) = runBlocking<Unit> {
        val (instance, instances) = install()
        mods(LWJGL3IFY_3, UNIMIXINS)
        val settings = File(paths.modsDir(ID).parentFile, "config/splash.properties").apply { parentFile!!.mkdirs() }
        settings.writeText("enabled=true\n")
        try {
            val log = launch(profiles(instances).prepare(instance), expectJava = 21, renderer = renderer, untilLoaded = true)
            assertTrue("FML never finished loading behind the splash", log.contains(LOADED))
            Log.i(TAG, "splash.properties after the run: ${settings.readText().lines().filter { it.isNotBlank() }}")
            assertTrue("the splash setting was not kept", settings.readText().contains("enabled=true"))
            assertFalse("the game log shows an EGL error", log.contains("EGL_BAD"))
        } finally {
            settings.delete()
        }
    }

    private suspend fun install(): Pair<Instance, TestInstances> {
        val engine = EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty())
        val fresh = Instance(ID, ID, "1.7.10", Loader.FORGE, "10.13.4.1614-1.7.10", createdAtEpochMs = 0)
        val installed = if (LaunchProfileStore(paths, io).load(ID) == null) liveInstall(paths, client, fresh, engine) else fresh.copy(installed = true, javaMajorVersion = 8)
        return installed to TestInstances(installed)
    }

    private fun profiles(instances: TestInstances) =
        Lwjgl3ifyProfiles(LaunchProfileStore(paths, io), instances, ContentHttp(client, io), TestDownloader(client), paths, io)

    /** Leaves exactly [jars] in mods/, each downloaded from Modrinth and checked against its sha1. */
    private suspend fun mods(vararg jars: Pair<String, String>) {
        val dir = paths.modsDir(ID).apply { mkdirs() }
        val keep = jars.map { (url, _) -> Uri.name(url) }.toSet()
        dir.listFiles().orEmpty().filter { it.name !in keep }.forEach { it.delete() }
        val downloader = TestDownloader(client)
        for ((url, sha1) in jars) downloader.download(DownloadRequest(url, File(dir, Uri.name(url)).path, sha1))
        Log.i(TAG, "mods: ${dir.list().orEmpty().toList()}")
    }

    private suspend fun start(instance: Instance, renderer: RendererId = RendererId.MOBILEGLUES): GameHandle {
        val session = TestSession(File(paths.sessionsDir(instance.id), "l3-${System.currentTimeMillis()}"))
        val engine = EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty())
        return engine.launch(instance, LaunchConfig(renderer, GraphicsApi.OPENGL, HEAP_MB, emptyList(), emptyMap(), emptyList()), account, session)
    }

    /** With [untilLoaded], runs until FML has loaded every mod and closed its splash, not just to the first frame. */
    private suspend fun launch(instance: Instance, expectJava: Int, renderer: RendererId = RendererId.MOBILEGLUES, untilLoaded: Boolean = false): String {
        val handle = start(instance, renderer)
        val spec = File(paths.cacheDir, "engine-launch").walkTopDown()
            .filter { it.name == GameLaunchSpec.FILE_NAME || it.name == GameLaunchSpec.CLAIMED_FILE_NAME }
            .maxByOrNull { it.lastModified() }?.let { GameLaunchSpec.json.decodeFromString(GameLaunchSpec.serializer(), it.readText()) }
        val reached = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
            handle.state.first { (it is GameState.Running && it.firstFrameAtNanos != null) || it is GameState.Exited }
        } ?: handle.state.value
        Log.i(TAG, "Java $expectJava run: $reached, runtime ${spec?.runtimeHome}")
        if (reached is GameState.Running) delay(10_000)
        if (reached is GameState.Running && untilLoaded) {
            val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                while (handle.state.value is GameState.Running && !gameLog(handle).contains(LOADED)) delay(1_000)
                handle.state.value is GameState.Running
            }
            Log.i(TAG, "loaded behind the splash: $loaded, state ${handle.state.value}")
            if (loaded == true) delay(10_000)
        }
        handle.stop()
        Log.i(TAG, "exit ${withTimeout(30_000) { handle.awaitExit() }}")
        val log = dumpLog(handle)
        if (reached !is GameState.Running) logThreadDump(spec)
        assertTrue("never reached a first frame: $reached", reached is GameState.Running)
        assertTrue("ran on ${spec?.runtimeHome}", spec?.runtimeHome?.endsWith("jre$expectJava") == true)
        assertTrue("the game log does not show Java $expectJava", Regex("""Java is .*version ${if (expectJava == 8) "1\\.8" else "$expectJava"}""").containsMatchIn(log))
        return log
    }

    /** The stacks the boot class printed when the first-frame watchdog stopped the game. */
    private fun logThreadDump(spec: GameLaunchSpec?) {
        val out = spec?.let { File(it.sessionDir, EngineImpl.GAME_OUTPUT) }?.takeIf { it.isFile }?.readText().orEmpty()
        val dump = out.substringAfter("PhoneLauncher: thread dump", "")
        Log.i(TAG, "==== thread dump (${dump.length} chars)")
        dump.lines().chunked(40).forEach { Log.i(TAG, it.joinToString("\n")) }
    }

    private fun gameLog(handle: GameHandle): String =
        (File(handle.gameDir, "logs/fml-client-latest.log").takeIf { it.isFile } ?: File(handle.gameDir, "logs/latest.log")).takeIf { it.isFile }?.readText().orEmpty()

    private fun dumpLog(handle: GameHandle): String {
        val log = File(handle.gameDir, "logs/fml-client-latest.log").takeIf { it.isFile } ?: File(handle.gameDir, "logs/latest.log")
        val text = log.takeIf { it.isFile }?.readText().orEmpty()
        Log.i(TAG, "==== ${log.absolutePath} (${text.length} chars)")
        text.lines().filter { it.isNotBlank() }.takeLast(300).chunked(40).forEach { Log.i(TAG, it.joinToString("\n")) }
        return text
    }

    private object Uri {
        fun name(url: String) = java.net.URLDecoder.decode(url.substringAfterLast('/'), "UTF-8")
    }

    private companion object {
        const val TAG = "Lwjgl3ifyLaunchTest"
        const val ID = "live1710forge"
        const val HEAP_MB = 1024
        const val FIRST_FRAME_TIMEOUT_MS = 8 * 60_000L
        const val LOAD_TIMEOUT_MS = 8 * 60_000L
        const val LOADED = "Forge Mod Loader has successfully loaded"
        const val MENU_WAIT_MS = 60_000L
        const val FRAMEBUFFER_UNDEFINED = "glCheckFramebufferStatus returned unknown status:33305"
        /** TODO(device-test): on the emulator 1.7.10 on Zink ends at its first framebuffer, before the main menu; a phone may not. */
        const val EMULATOR_ZINK_FRAMEBUFFER = "1.7.10 on Zink ends at its first framebuffer (GL_FRAMEBUFFER_UNDEFINED) on this device"

        val LWJGL3IFY_3 = "https://cdn.modrinth.com/data/eC4lt4Oy/versions/6zZkpySb/lwjgl3ify-3.1.0.jar" to "a6d5a2c2396a47dbb94cba3eda11a0b4cd7eb281"
        val LWJGL3IFY_2 = "https://cdn.modrinth.com/data/eC4lt4Oy/versions/jNoxhKHL/lwjgl3ify-2.1.18.jar" to "7bc3468e9c7944823c816f1e4aa8ea53dbf3e32f"
        val UNIMIXINS = "https://cdn.modrinth.com/data/ghjoiQAl/versions/SeOh2lEZ/%2Bunimixins-all-1.7.10-0.3.1.jar" to "75f9251b1ac4eeacdce0b86a1a68bd8ff4fbf604"

        val account = Account("probe", "PlProbePlayer", "5f2c0d9e8b7a4c3d9e1f0a2b3c4d5e6f", "2535478123456789", ownsGame = true,
            accessToken = "probe-token", accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.MICROSOFT)
    }
}
