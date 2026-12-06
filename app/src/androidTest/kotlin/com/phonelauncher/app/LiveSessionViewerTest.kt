package com.phonelauncher.app

import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.ui.sessions.SessionDetailScreen
import com.phonelauncher.app.ui.sessions.SessionDetailViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ThemeMode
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

/** Plays Fabric 1.21.4 to the title screen, stops it, and opens the session it recorded in the session viewer. */
@RunWith(AndroidJUnit4::class)
class LiveSessionViewerTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val context = live.context
    private val graph = live.graph

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test
    fun realSessionChart() {
        val (instanceId, dir) = runBlocking {
            val instance = live.installed(INSTANCE, "1.21.4", Loader.FABRIC)
            live.play(instance, "viewer-game-fabric-1214")
            instance.id to File(live.stop(instance).dirPath)
        }
        val frames = runBlocking { graph.sessions().frames(dir) }
        val stats = runBlocking { graph.sessions().stats(dir) }
        val gaps = frames.asList().zipWithNext { a, b -> (b - a) / 1e6 }.sorted()
        Log.i(TAG, "${dir.name}: ${frames.size} frames over ${(frames.last() - frames.first()) / 1_000_000} ms; " +
            "frame time p50 ${"%.1f".format(gaps[gaps.size / 2])} ms, max ${"%.1f".format(gaps.last())} ms; $stats")
        assertEquals("stats.json frame count against frames.bin", frames.size.toLong(), stats.frameCount)
        assertTrue("frames.bin out of order", gaps.first() >= 0.0)
        assertTrue("median frame time ${gaps[gaps.size / 2]} ms", gaps[gaps.size / 2] in 1.0..2_000.0)

        val vm = SessionDetailViewModel(instanceId, dir.path, graph.sessions(), com.phonelauncher.app.ui.logs.LogExport(com.phonelauncher.app.fake.FakeAccountManager(com.phonelauncher.app.fake.FakeTiming()), context.cacheDir.resolve("share"), kotlinx.coroutines.Dispatchers.IO))
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        host.onActivity {
            it.setContent {
                LauncherTheme(themeMode = ThemeMode.LIGHT) {
                    val state by vm.state.collectAsState()
                    SessionDetailScreen(state, SnackbarHostState(), {}, {}, {}, {})
                }
            }
        }
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasContentDescription("Frame time graph", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val file = File(context.filesDir, "play-live-shots/viewer-fabric-1214.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${file.path}")
        host.close()
    }

    private companion object {
        const val TAG = "PlayLiveTest"
        const val INSTANCE = "Fabric 1.21.4 live"
    }
}
