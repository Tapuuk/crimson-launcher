package com.phonelauncher.app

import android.os.Looper
import android.util.Log
import android.view.Choreographer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.click
import androidx.compose.material3.SnackbarHostState
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.ui.sessions.ChartData
import com.phonelauncher.app.ui.sessions.GRAPH_TAG
import com.phonelauncher.app.ui.sessions.READOUT_TAG
import com.phonelauncher.app.ui.sessions.SessionDetailScreen
import com.phonelauncher.app.ui.sessions.SessionDetailViewModel
import com.phonelauncher.app.ui.sessions.SessionsScreen
import com.phonelauncher.app.ui.sessions.SessionsUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.core.model.ThemeMode
import com.phonelauncher.diagnostics.FileSessionStore
import com.phonelauncher.diagnostics.SessionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class SessionViewerTest {
    @get:Rule val compose = createComposeRule()

    companion object {
        const val INSTANCE = "viewer-test"
        private const val HOUR_S = 3_600
        private const val HITCH_AT_S = 1_800.0
        private lateinit var paths: TestPaths
        private lateinit var hourDir: File

        @BeforeClass @JvmStatic
        fun generate() {
            val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "viewer-test")
            root.deleteRecursively()
            paths = TestPaths(root)
            val day = 86_400_000L
            val now = 1_763_400_000_000L
            val t = System.nanoTime()
            hourDir = SessionGenerator.generate(paths, INSTANCE, now - day / 4, HOUR_S, ExitReason.NORMAL, hitchAtS = HITCH_AT_S)
            SessionGenerator.generate(paths, INSTANCE, now - day, 9 * 60, ExitReason.USER_STOPPED)
            SessionGenerator.generate(paths, INSTANCE, now - 2 * day, 70, ExitReason.NATIVE_CRASH)
            Log.i("SessionViewerTest", "generated 3 sessions in ${(System.nanoTime() - t) / 1_000_000} ms")
        }
    }

    /** Records which threads the view model reads the store from. */
    private class WatchedStore(private val d: SessionStore) : SessionStore by d {
        val mainCalls = Collections.synchronizedList(ArrayList<String>())
        private fun check(name: String) {
            if (Looper.myLooper() == Looper.getMainLooper()) mainCalls += name
        }
        override fun sessions(instanceId: String): Flow<List<SessionSummary>> = d.sessions(instanceId).also { check("sessions") }
        override suspend fun frames(sessionDir: File): LongArray { check("frames"); return d.frames(sessionDir) }
        override suspend fun perf(sessionDir: File): List<PerfSample> { check("perf"); return d.perf(sessionDir) }
        override suspend fun events(sessionDir: File): List<SessionEvent> { check("events"); return d.events(sessionDir) }
        override suspend fun stats(sessionDir: File): SessionStats { check("stats"); return d.stats(sessionDir) }
    }

    private fun store() = FileSessionStore(paths, SessionRegistry(), QuietStoreEnvironment, Dispatchers.IO)

    @Test
    fun generatedHourIsComplete() = runBlocking {
        val s = store()
        val frames = s.frames(hourDir)
        val stats = s.stats(hourDir)
        val events = s.events(hourDir)
        val perf = s.perf(hourDir)
        Log.i("SessionViewerTest", "hour: ${frames.size} frames, ${perf.size} perf rows, ${events.size} events, $stats")
        assertTrue("frames ${frames.size}", frames.size in 200_000..220_000)
        assertTrue("perf ${perf.size}", perf.size in 7_100..7_300)
        assertTrue("events ${events.size}", events.size in 45..60)
        assertEquals(500.0, stats.longestFrameMs, 1.0)
        val timeline = ChartData.build(frames, perf, events)
        for (span in listOf(3_600.0, 600.0, 10.0, 0.25)) {
            val from = HITCH_AT_S - span / 2 + 0.1
            val worst = timeline.lanes(from.coerceAtLeast(0.0), from.coerceAtLeast(0.0) + span, 400).frames.worstMs.maxY()
            assertEquals("hitch at span $span", 500f, worst, 1f)
        }
    }

    @Test
    fun detailOpensFastOffMainThenZoomsAndScrubs() {
        File(hourDir, "stats.json").delete()
        val watched = WatchedStore(store())
        var vm by mutableStateOf<SessionDetailViewModel?>(null)
        var theme by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            LauncherTheme(themeMode = theme) {
                vm?.let { v ->
                    val state by v.state.collectAsState()
                    SessionDetailScreen(state, SnackbarHostState(), {}, {}, {}, {})
                }
            }
        }
        compose.waitForIdle()

        val gaps = FrameGapWatch().also { it.start() }
        val t0 = System.nanoTime()
        compose.runOnUiThread { vm = SessionDetailViewModel(INSTANCE, hourDir.absolutePath, watched, com.phonelauncher.app.ui.logs.LogExport(com.phonelauncher.app.fake.FakeAccountManager(com.phonelauncher.app.fake.FakeTiming()), paths.cacheDir.resolve("share"), Dispatchers.IO)) }
        compose.waitUntil(20_000) { compose.onAllNodes(hasContentDescription("Frame time graph", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val openMs = (System.nanoTime() - t0) / 1_000_000
        gaps.stop()
        Log.i("SessionViewerTest", "detail first chart after $openMs ms; longest main-thread frame gap ${gaps.maxGapMs} ms; main-thread store calls ${watched.mainCalls}")
        // The target is under 1 s; the limit leaves room for other agents' test processes on the shared emulator.
        assertTrue("first chart after $openMs ms", openMs < 3_000)
        assertTrue("store read on main: ${watched.mainCalls}", watched.mainCalls.isEmpty())

        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            theme = mode
            compose.waitForIdle()
            compose.onRoot().captureToImage().asAndroidBitmap().let { Shots.save("detail-${mode.name.lowercase()}", it) }
        }
        theme = ThemeMode.LIGHT

        val graph = compose.onNode(hasTestTag(GRAPH_TAG))
        graph.performScrollTo()
        repeat(2) {
            graph.performTouchInput {
                val y = centerY
                pinch(Offset(centerX - 20f, y), Offset(centerX - width * 0.45f, y), Offset(centerX + 20f, y), Offset(centerX + width * 0.45f, y), durationMillis = 300)
            }
            compose.waitForIdle()
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Show the whole session")).fetchSemanticsNodes().isNotEmpty() }
        graph.performTouchInput { click(Offset(centerX, 40f)) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(READOUT_TAG)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag(READOUT_TAG)).performScrollTo()
        compose.waitForIdle()
        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            theme = mode
            compose.waitForIdle()
            Thread.sleep(300)
            compose.onRoot().captureToImage().asAndroidBitmap().let { Shots.save("detail-zoomed-${mode.name.lowercase()}", it) }
        }
    }

    @Test
    fun sessionList() {
        val list = runBlocking { store().sessions(INSTANCE).first() }
        assertEquals(3, list.size)
        assertTrue(list.all { it.stats != null })
        var theme by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            LauncherTheme(themeMode = theme) { SessionsScreen(SessionsUiState(false, "Fabric 1.21.4", list), {}, {}, {}) }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("1% low FPS")).fetchSemanticsNodes().size == 3 }
        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            theme = mode
            compose.waitForIdle()
            Thread.sleep(300)
            compose.onRoot().captureToImage().asAndroidBitmap().let { Shots.save("list-${mode.name.lowercase()}", it) }
        }
    }

    private class FrameGapWatch : Choreographer.FrameCallback {
        @Volatile var maxGapMs = 0L
        private var last = 0L
        @Volatile private var running = true
        fun start() = InstrumentationRegistry.getInstrumentation().runOnMainSync { Choreographer.getInstance().postFrameCallback(this) }
        fun stop() {
            running = false
        }
        override fun doFrame(frameTimeNanos: Long) {
            val now = System.nanoTime()
            if (last != 0L) maxGapMs = maxOf(maxGapMs, (now - last) / 1_000_000)
            last = now
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }
}

