package com.phonelauncher.engine

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Optional

/**
 * Minecraft 26.3 opens three SDL windows at start, and SDL on Android has one. The engine's hook hands every later
 * window the first one; this runs 26.3 to its first frame through [SdlWindowDriver]. Needs the network:
 * `-e liveNetwork true`.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class SdlWindowDeviceTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paths = TestPaths(File(ctx.filesDir, "live-game"))
    private val client = liveClient()

    @Before fun requireOptIn() = requireLiveNetwork()

    @Test fun oneWindowSurvivesPauseResumeAndAResolutionChange() = run(RendererId.MOBILEGLUES) { log -> EMULATOR_SHADERS.takeIf { SHADERS_FAILED in log } }

    @Test fun zinkGivesSdlItsWindow() {
        assumeTrue("no Vulkan 1.1", ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000))
        run(RendererId.ZINK) { log -> EMULATOR_ZINK.takeIf { ZINK_PIPELINES_FAILED in log } }
    }

    private fun run(renderer: RendererId, knownStop: (String) -> String?) = runBlocking<Unit> {
        val instance = liveInstall(paths, client, Instance(ID, ID, VERSION, Loader.VANILLA, createdAtEpochMs = 0))
        val session = TestSession(File(paths.sessionsDir(instance.id), "sdl-${System.currentTimeMillis()}"))
        val engine = EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty())
        val handle = engine.launch(instance, LaunchConfig(renderer, GraphicsApi.OPENGL, HEAP_MB, emptyList(), emptyMap(), emptyList()), account, session)
        try {
            val reached = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
                handle.state.first { (it is GameState.Running && it.firstFrameAtNanos != null) || it is GameState.Exited }
            } ?: handle.state.value
            Log.i(TAG, "first frame: $reached")
            assertTrue("never reached a first frame: $reached", reached is GameState.Running)
            SdlWindowDriver(ctx, paths).check(handle, renderer, minWindows = 3, putsContextsAside = false, knownStop = knownStop)
        } finally {
            handle.stop()
            Log.i(TAG, "exit ${withTimeoutOrNull(30_000) { handle.awaitExit() }}")
            val gameLog = File(handle.gameDir, "logs/latest.log").takeIf { it.isFile }?.readLines().orEmpty()
            gameLog.takeLast(200).chunked(40).forEach { Log.i(TAG, it.joinToString("\n")) }
        }
    }

    private companion object {
        const val TAG = "SdlWindowDeviceTest"
        const val VERSION = "26.3"
        const val ID = "live263"
        const val HEAP_MB = 1024
        const val FIRST_FRAME_TIMEOUT_MS = 8 * 60_000L
        const val SHADERS_FAILED = "Failed to load required shader programs"
        /** The emulator's GLES compiler rejects the GLSL MobileGlues makes of 26.3's shaders, so the game stops after loading. */
        const val EMULATOR_SHADERS =
            "the emulator's GLES compiler rejects MobileGlues' 26.3 shaders, so the game stops at loading; lwjgl3ify 3 covers the rest"
        const val ZINK_PIPELINES_FAILED = "ZINK: vkCreateGraphicsPipelines failed"
        /** The emulator's Vulkan can't build Zink's 26.3 pipelines, so the game stops drawing after its first frames. */
        const val EMULATOR_ZINK =
            "the emulator's Vulkan fails Zink's 26.3 graphics pipelines, so the game stops drawing at loading; TODO(device-test) on a phone"

        val account = Account("probe", "PlProbePlayer", "5f2c0d9e8b7a4c3d9e1f0a2b3c4d5e6f", "2535478123456789", ownsGame = true,
            accessToken = "probe-token", accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.MICROSOFT)
    }
}
