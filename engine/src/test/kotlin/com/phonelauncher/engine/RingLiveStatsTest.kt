package com.phonelauncher.engine

import com.phonelauncher.engine.frames.RingLiveStats
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RingLiveStatsTest {
    private val ms = 1_000_000L

    @Test fun fpsCountsTheNewestSecondOfFrames() {
        val ts = LongArray(121) { it * 20 * ms }
        val s = RingLiveStats.stats(ts, ts.size, ts.last() + 5 * ms)
        assertEquals(50f, s.fps, 0.01f)
        assertEquals(120, s.recentFrameMs.size)
        assertEquals(20f, s.recentFrameMs.last(), 0.001f)
    }

    @Test fun aHitchShowsInTheFrameTimes() {
        val ts = longArrayOf(0, 16 * ms, 32 * ms, 532 * ms, 548 * ms)
        val s = RingLiveStats.stats(ts, ts.size, 550 * ms)
        assertArrayEquals(floatArrayOf(16f, 16f, 500f, 16f), s.recentFrameMs, 0.001f)
        assertEquals(4 * 1e9f / (548 * ms), s.fps, 0.01f)
    }

    @Test fun noFrameForASecondIsZeroFps() {
        val ts = longArrayOf(0, 16 * ms, 32 * ms)
        assertEquals(0f, RingLiveStats.stats(ts, 3, 1_100 * ms).fps)
    }

    @Test fun fewerThanTwoFramesHaveNoStats() {
        assertEquals(0, RingLiveStats.stats(longArrayOf(5), 1, 6).recentFrameMs.size)
    }
}
