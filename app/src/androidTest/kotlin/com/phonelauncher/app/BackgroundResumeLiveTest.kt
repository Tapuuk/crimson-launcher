package com.phonelauncher.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.GameResumer
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.frames.RingLiveStats
import com.phonelauncher.engine.launch.GameChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Live: Home during a vanilla game, a minute in the background, then back to a game that still draws. Needs `-e liveNetwork true`. */
@RunWith(AndroidJUnit4::class)
class BackgroundResumeLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun vanillaSurvivesAMinuteInTheBackground() = survivesTheBackground("Vanilla 1.21.4 live", "1.21.4", RendererId.MOBILEGLUES)

    /** Minecraft 26.3 on its own Vulkan backend dies with "GPU timeout attempting to acquire next frame" after a minute away. */
    @Test fun vulkan263SurvivesTheBackground() = survivesTheBackground("26.3 live", "26.3", RendererId.NATIVE_VULKAN)

    private fun survivesTheBackground(name: String, mc: String, renderer: RendererId) = runBlocking {
        val instance = live.installed(name, mc, Loader.VANILLA, renderer)
        live.play(instance, "background-before")
        val launcher = graph.launcher()
        val ring = File(graph.paths().cacheDir, "engine-launch").listFiles().orEmpty()
            .map { GameChannel(it).ring }.filter { it.isFile }.maxBy { it.lastModified() }
        background(launcher)
        delay(InstrumentationRegistry.getArguments().getString("holdMs")?.toLong() ?: 0L)
        assertTrue("no game task to resume", GameResumer(live.context).resume())
        delay(5_000)
        assertEquals("com.phonelauncher.engine.game.GameActivity", live.resumed())
        live.shot("background-after")
        val fps = withTimeout(30_000) { RingLiveStats.flow(ring).first { it.fps > 0f } }.fps
        Log.i(TAG, "resumed at $fps FPS")
        assertTrue("the game ended after resume: ${launcher.state.value}", launcher.state.value is LaunchState.Playing)
        val log = File(graph.paths().gameDir(instance.id), "logs/latest.log").readText()
        assertTrue("the game timed out acquiring a frame", "GPU timeout" !in log)
        live.stop(instance)
        Unit
    }

    private suspend fun background(launcher: com.phonelauncher.app.launch.LaunchController) {
        device.pressHome()
        repeat(12) {
            delay(5_000)
            Log.i(TAG, "background +${(it + 1) * 5} s: ${launcher.state.value}")
            assertTrue("the game ended in the background: ${launcher.state.value}", launcher.state.value is LaunchState.Playing)
        }
    }

    private companion object {
        const val TAG = "BackgroundResume"
    }
}
