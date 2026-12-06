package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.SessionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionStatsCalculatorTest {
    private val ms = 1_000_000L

    @Test
    fun lowsAndStuttersOnKnownData() {
        // 1000 frame times: 980 x 16 ms, 15 x 40 ms, 5 x 100 ms, spikes spread every 50 frames.
        val spikes = HashMap<Int, Long>()
        for (k in 0 until 20) spikes[40 + k * 50] = if (k < 15) 40 * ms else 100 * ms
        val frames = syntheticFrames(1001, 16 * ms, spikes)

        val s = SessionStatsCalculator.compute(frames, emptyList(), emptyList())

        assertEquals(1001L, s.frameCount)
        assertEquals(16.0, s.medianFrameMs, 1e-9)
        // Nearest rank: the 990th smallest is 40 ms, the 999th smallest is 100 ms.
        assertEquals(25.0, s.low1PctFps, 1e-9)
        assertEquals(10.0, s.low01PctFps, 1e-9)
        assertEquals(20, s.stutterCount)
        assertEquals(100.0, s.longestFrameMs, 1e-9)
        val spanMs = 980 * 16 + 15 * 40 + 5 * 100
        assertEquals(1000 * 1000.0 / spanMs, s.avgFps, 1e-9)
        assertEquals(spanMs.toLong(), s.durationMs)
        assertNull(s.peakHeapBytes)
    }

    @Test
    fun slowButSteadyFramesAreNotStutters() {
        // A permanent drop from 60 to 20 FPS counts once, then the rolling median catches up.
        val spikes = (500 until 1000).associateWith { 50 * ms }
        val frames = syntheticFrames(1001, 16 * ms, spikes)
        val count = SessionStatsCalculator.stutterCount(SessionStatsCalculator.frameIntervals(frames))
        assertEquals(60, count)
    }

    @Test
    fun noStutterBeforeThirtyFrames() {
        val spikes = mapOf(5 to 100 * ms, 28 to 100 * ms, 29 to 100 * ms, 30 to 100 * ms)
        val frames = syntheticFrames(101, 16 * ms, spikes)
        // Gaps 5, 28 and 29 come before 30 earlier frames exist; gap 30 has exactly 30 before it.
        assertEquals(1, SessionStatsCalculator.stutterCount(SessionStatsCalculator.frameIntervals(frames)))
    }

    @Test
    fun throttledTimeAndPeakHeap() {
        val perf = listOf(
            sample(0, thermal = 1, heap = 100),
            sample(500 * ms, thermal = 3, heap = 900),
            sample(1000 * ms, thermal = 4, heap = 300),
            sample(1500 * ms, thermal = 1, heap = null),
            sample(2000 * ms, thermal = 1),
        )
        val events = listOf(SessionEvent.ThermalStatus(1750 * ms, 0, 2))
        val s = SessionStatsCalculator.compute(LongArray(0), perf, events, durationMs = 3000, endMonoNanos = 3000 * ms)
        // 500..1500 from perf rows, then MODERATE from the event at 1750 until the next row at 2000.
        assertEquals(1250L, s.throttledMs)
        assertEquals(900L, s.peakHeapBytes)
        assertEquals(3000L, s.durationMs)
        assertEquals(0.0, s.avgFps, 0.0)
    }

    @Test
    fun lastThrottledStatusLastsUntilTheEnd() {
        val perf = listOf(sample(0, thermal = 1), sample(1000 * ms, thermal = 2), sample(1500 * ms, thermal = 3))
        assertEquals(2000L, SessionStatsCalculator.throttledMs(perf, emptyList(), endMonoNanos = 3000 * ms))
        assertEquals(500L, SessionStatsCalculator.throttledMs(perf, emptyList(), endMonoNanos = null))
    }

    @Test
    fun percentileNearestRank() {
        val sorted = LongArray(100) { it + 1L }
        assertEquals(99L, SessionStatsCalculator.percentile(sorted, 0.99))
        assertEquals(100L, SessionStatsCalculator.percentile(sorted, 0.999))
        assertEquals(0L, SessionStatsCalculator.percentile(LongArray(0), 0.99))
    }

    @Test
    fun handComputedFixture() {
        // 40 gaps: 35 x 16 ms, then 40, 30, 33, 16, 16 ms. Total 35*16 + 40 + 30 + 33 + 32 = 695 ms.
        val gaps = LongArray(35) { 16 * ms } + longArrayOf(40 * ms, 30 * ms, 33 * ms, 16 * ms, 16 * ms)
        val frames = LongArray(41)
        frames[0] = 7_000 * ms
        for (i in gaps.indices) frames[i + 1] = frames[i] + gaps[i]
        val perf = listOf(
            sample(7_000 * ms, thermal = 0, heap = 500),
            sample(7_200 * ms, thermal = 2, heap = 700),
            sample(7_400 * ms, thermal = null, heap = 650),
            sample(7_600 * ms, thermal = 1, heap = 900),
        )

        val s = SessionStatsCalculator.compute(frames, perf, emptyList())

        assertEquals(41L, s.frameCount)
        assertEquals(695L, s.durationMs)
        assertEquals(40 * 1000.0 / 695, s.avgFps, 1e-9)
        // Sorted gaps: 37 x 16, 30, 33, 40. Even count: mean of the 20th and 21st, both 16.
        assertEquals(16.0, s.medianFrameMs, 1e-9)
        // Nearest rank ceil(0.99 * 40) = 40 and ceil(0.999 * 40) = 40: both the 40 ms gap.
        assertEquals(25.0, s.low1PctFps, 1e-9)
        assertEquals(25.0, s.low01PctFps, 1e-9)
        // Rolling median of the 35 gaps before is 16, so the limit is 32 ms: 40 and 33 stutter, 30 doesn't.
        assertEquals(2, s.stutterCount)
        assertEquals(40.0, s.longestFrameMs, 1e-9)
        // MODERATE from 7200 until the next known status at 7600; the row without a status is skipped.
        assertEquals(400L, s.throttledMs)
        assertEquals(900L, s.peakHeapBytes)
    }
}
