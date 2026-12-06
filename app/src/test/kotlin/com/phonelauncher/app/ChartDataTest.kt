package com.phonelauncher.app

import com.phonelauncher.app.ui.sessions.ChartData
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartDataTest {
    private val ms = 1_000_000L

    @Test
    fun frameBucketsKeepTheWorstFrameAndAverage() {
        val frames = longArrayOf(0, 16 * ms, 32 * ms, 132 * ms, 148 * ms, 1_000 * ms)
        val b = ChartData.bucketFrames(frames, 0.0, 1.0, 2)
        // Frames ending in the first half: 16, 16, 100, 16.
        assertEquals(37f, b.avgMs.ys[0], 0.01f)
        // The 852 ms frame starts in the first half, so both halves show it as their worst.
        assertEquals(852f, b.worstMs.ys[0], 0.01f)
        assertEquals(852f, b.worstMs.ys[1], 0.01f)
        assertEquals(852f, b.avgMs.ys[1], 0.01f)
    }

    @Test
    fun aBucketUnderOneLongFrameShowsThatFrame() {
        val frames = longArrayOf(0, 16 * ms, 1_016 * ms, 1_032 * ms)
        val b = ChartData.bucketFrames(frames, 0.0, 1.1, 11)
        for (i in 1..9) {
            assertEquals(1000f, b.worstMs.ys[i], 0.01f)
            assertEquals(1000f, b.avgMs.ys[i], 0.01f)
        }
    }

    @Test
    fun noFramesMeansGaps() {
        val b = ChartData.bucketFrames(longArrayOf(0, 16 * ms), 0.0, 10.0, 10)
        assertTrue(b.avgMs.ys[5].isNaN())
        assertTrue(b.worstMs.ys[5].isNaN())
    }

    @Test
    fun aSingleHitchInAnHourStaysVisibleAtEveryZoom() {
        val frameNs = 16_666_667L
        val hitchAt = 216_000 / 2
        val frames = LongArray(216_001)
        for (i in 1 until frames.size) frames[i] = frames[i - 1] + if (i == hitchAt) 500 * ms else frameNs
        val hitchStartS = frames[hitchAt - 1] / 1e9
        val hourS = frames.last() / 1e9

        val ranges = listOf(
            0.0 to hourS,
            hitchStartS - 600 to hitchStartS + 600,
            hitchStartS - 5 to hitchStartS + 5,
            hitchStartS + 0.1 to hitchStartS + 0.35,
        )
        for ((from, to) in ranges) {
            for (buckets in listOf(32, 400, 800)) {
                val b = ChartData.bucketFrames(frames, from, to, buckets)
                assertEquals("range $from..$to, $buckets buckets", 500f, b.worstMs.maxY(), 0.01f)
            }
        }
        // Zoomed out, only the one or two buckets the hitch overlaps rise above ~16.7 ms.
        val full = ChartData.bucketFrames(frames, 0.0, hourS, 400)
        assertTrue(full.worstMs.ys.count { it > 20f } in 1..2)
        assertEquals(16.67f, full.avgMs.ys[0], 0.01f)
    }

    @Test
    fun samplesInRangeKeepPeaksWhenThereAreTooMany() {
        val xs = FloatArray(1000) { it * 0.5f }
        val ys = FloatArray(1000) { if (it == 637) 99f else 1f }
        val s = ChartData.bucketSamples(xs, ys, 0.0, 500.0, 100)
        assertEquals(100, s.size)
        assertEquals(99f, s.maxY(), 0f)
        val zoomed = ChartData.bucketSamples(xs, ys, 300.0, 310.0, 100)
        assertEquals(299.5f, zoomed.xs.first(), 0f)
        assertEquals(310f, zoomed.xs.last(), 0f)
        assertEquals(22, zoomed.size)
    }

    @Test
    fun readoutAtAMoment() {
        val frames = longArrayOf(1_000 * ms, 1_016 * ms, 1_532 * ms, 1_548 * ms)
        val perf = listOf(
            perf(1_000 * ms, heapMb = 100, thermal = 0, cores = listOf(1_800_000L, null)),
            perf(1_500 * ms, heapMb = 300, thermal = 2, cores = listOf(2_000_000L, 1_000_000L)),
        )
        val events = listOf(SessionEvent.LowMemory(1_400 * ms, 0, 1), SessionEvent.Note(1_300 * ms, 0, "x", "y"))
        val t = ChartData.build(frames, perf, events)

        val r = t.readout(0.3)
        assertEquals(516f, r.frameMs!!, 0.01f)
        assertEquals(300f, r.heapMb!!, 0.01f)
        assertEquals(1024f, r.heapMaxMb!!, 0.01f)
        assertEquals(2, r.thermal)
        assertEquals(2000f, r.cpuMaxMhz!!, 0.01f)
        assertEquals(1500f, r.cpuAvgMhz!!, 0.01f)
        assertTrue(r.nearestEvent!!.event is SessionEvent.LowMemory)
        assertNull(t.readout(0.9).frameMs)
    }

    private fun perf(mono: Long, heapMb: Long, thermal: Int, cores: List<Long?>) = PerfSample(
        monoNanos = mono, rssKb = null, pssKb = null, availMemBytes = null, lowMemory = null,
        heapUsedBytes = heapMb * 1024 * 1024, heapCommittedBytes = null, heapMaxBytes = 1024L * 1024 * 1024,
        gcCount = null, gcTimeMs = null, threadCount = null, processCpuPct = null, cpuFreqKhz = cores,
        batteryPct = null, batteryTempC = null, charging = null, thermalStatus = thermal, thermalHeadroom = null, gpuBusyPct = null,
    )
}
