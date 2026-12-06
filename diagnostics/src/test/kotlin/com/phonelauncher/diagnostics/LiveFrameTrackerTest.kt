package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.LiveFrameStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LiveFrameTrackerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ms = 1_000_000L

    @Test
    fun keepsTheLatestWindowOldestFirst() {
        val t = LiveFrameTracker(window = 4)
        val stamps = longArrayOf(0, 10 * ms, 30 * ms, 60 * ms, 100 * ms, 150 * ms)
        t.add(stamps, stamps.size)
        t.publish(150 * ms)
        assertArrayEquals(floatArrayOf(20f, 30f, 40f, 50f), t.state.value.recentFrameMs, 1e-4f)
        // 4 frames in 140 ms.
        assertEquals(4 * 1000f / 140f, t.state.value.fps, 1e-3f)
    }

    @Test
    fun fpsCountsOnlyTheLastSecond() {
        val t = LiveFrameTracker()
        // 30 frames at 50 ms, then 60 at 10 ms: the last second holds 60 x 10 ms and 8 x 50 ms.
        val stamps = ArrayList<Long>()
        var now = 0L
        stamps += now
        repeat(30) { now += 50 * ms; stamps += now }
        repeat(60) { now += 10 * ms; stamps += now }
        t.add(stamps.toLongArray(), stamps.size)
        t.publish(now)
        assertEquals(68f, t.state.value.fps, 1e-3f)
        assertEquals(90, t.state.value.recentFrameMs.size)
    }

    @Test
    fun dropsToZeroWhenFramesStopAndOnlyPublishesChanges() {
        val t = LiveFrameTracker()
        t.add(longArrayOf(0, 16 * ms, 32 * ms), 3)
        t.publish(40 * ms)
        val first = t.state.value
        t.publish(500 * ms)
        assertSame(first, t.state.value)
        t.publish(1_100 * ms)
        assertEquals(0f, t.state.value.fps, 0f)
        assertEquals(2, t.state.value.recentFrameMs.size)
    }

    @Test
    fun recordingSessionPublishesLiveStatsFromItsDrain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = FakeClock()
        val paths = FakePaths(tmp.newFolder("root"))
        val session = SessionRecorder(paths, FakeEnvironment(clock, null), SessionRegistry(), dispatcher).start(sessionStart())
        assertEquals(0, session.live.value.recentFrameMs.size)

        val frames = LongArray(300) { clock.mono + it * 16_666_667L }
        val source = FakeFrames(frames, perDrain = 100)
        session.attach(FakeHandle(source, tmp.newFolder("game")))
        clock.mono = frames.last()
        runCurrent()
        repeat(3) {
            advanceTimeBy(250)
            runCurrent()
        }
        val live = session.live.value
        assertEquals(LiveFrameStats.WINDOW, live.recentFrameMs.size)
        assertEquals(60f, live.fps, 0.1f)
        assertEquals(16.667f, live.recentFrameMs.last(), 1e-3f)

        session.close(ExitInfo(0, null, ExitReason.NORMAL, clock.wall))
        session.awaitClosed()
        assertArrayEquals(frames, readFrames(java.io.File(session.dir, SessionFiles.FRAMES_BIN)))
    }
}
