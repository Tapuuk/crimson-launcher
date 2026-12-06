package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStats
import kotlin.math.ceil

/**
 * Derived numbers for one session.
 *
 * - Frame time = gap between consecutive present timestamps; non-positive gaps are skipped.
 * - Percentiles use nearest rank. The 1% and 0.1% lows are the FPS of the 99th and 99.9th percentile frame time.
 * - A stutter is a frame longer than [STUTTER_FACTOR] x the median of the up to [STUTTER_WINDOW] frames before it,
 *   counted once at least [STUTTER_MIN_WINDOW] frames came before.
 * - Thermally throttled time is time spent at status >= [THROTTLED_STATUS], which is
 *   PowerManager.THERMAL_STATUS_MODERATE, the level where Android expects apps to start cutting load.
 *   The last known status lasts until the session end.
 */
object SessionStatsCalculator {
    const val STUTTER_WINDOW = 120
    const val STUTTER_MIN_WINDOW = 30
    const val STUTTER_FACTOR = 2.0
    const val THROTTLED_STATUS = 2

    fun compute(
        frames: LongArray,
        perf: List<PerfSample>,
        events: List<SessionEvent>,
        durationMs: Long? = null,
        endMonoNanos: Long? = null,
    ): SessionStats {
        val intervals = frameIntervals(frames)
        val sorted = intervals.copyOf().also { it.sort() }
        val spanNs = if (frames.size >= 2) frames.last() - frames.first() else 0L
        return SessionStats(
            durationMs = durationMs ?: (spanNs / 1_000_000),
            frameCount = frames.size.toLong(),
            avgFps = if (spanNs > 0) intervals.size * 1e9 / spanNs else 0.0,
            medianFrameMs = median(sorted) / 1e6,
            low1PctFps = fps(percentile(sorted, 0.99)),
            low01PctFps = fps(percentile(sorted, 0.999)),
            stutterCount = stutterCount(intervals),
            longestFrameMs = (sorted.lastOrNull() ?: 0L) / 1e6,
            throttledMs = throttledMs(perf, events, endMonoNanos ?: lastMono(frames, perf)),
            peakHeapBytes = perf.mapNotNull { it.heapUsedBytes }.maxOrNull(),
        )
    }

    fun frameIntervals(frames: LongArray): LongArray {
        if (frames.size < 2) return LongArray(0)
        val out = LongArray(frames.size - 1)
        var n = 0
        for (i in 1 until frames.size) {
            val d = frames[i] - frames[i - 1]
            if (d > 0) out[n++] = d
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    /** Nearest-rank percentile of an ascending array; 0 when empty. */
    fun percentile(sorted: LongArray, p: Double): Long {
        if (sorted.isEmpty()) return 0
        val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun median(sorted: LongArray): Double {
        if (sorted.isEmpty()) return 0.0
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun fps(frameNs: Long): Double = if (frameNs > 0) 1e9 / frameNs else 0.0

    fun stutterCount(intervals: LongArray): Int {
        val window = SortedWindow(STUTTER_WINDOW)
        var count = 0
        for (d in intervals) {
            if (window.size >= STUTTER_MIN_WINDOW && d > STUTTER_FACTOR * window.median()) count++
            window.push(d)
        }
        return count
    }

    /** The latest monotonic time any frame or perf row shows; null when there is none. */
    fun lastMono(frames: LongArray, perf: List<PerfSample>): Long? {
        val f = frames.lastOrNull()
        val p = perf.lastOrNull()?.monoNanos
        return if (f == null) p else if (p == null) f else maxOf(f, p)
    }

    fun throttledMs(perf: List<PerfSample>, events: List<SessionEvent>, endMonoNanos: Long?): Long {
        val points = ArrayList<Pair<Long, Int>>(perf.size + 8)
        perf.forEach { s -> s.thermalStatus?.let { points += s.monoNanos to it } }
        events.forEach { e -> if (e is SessionEvent.ThermalStatus) points += e.monoNanos to e.status }
        points.sortBy { it.first }
        var totalNs = 0L
        for (i in points.indices) {
            if (points[i].second < THROTTLED_STATUS) continue
            val until = if (i + 1 < points.size) points[i + 1].first else endMonoNanos ?: points[i].first
            totalNs += maxOf(0L, until - points[i].first)
        }
        return totalNs / 1_000_000
    }

    /** The last [capacity] values kept both in arrival order and sorted, for an O(capacity) rolling median. */
    private class SortedWindow(private val capacity: Int) {
        private val ring = LongArray(capacity)
        private val sorted = LongArray(capacity)
        private var head = 0
        var size = 0
            private set

        fun push(v: Long) {
            if (size == capacity) {
                remove(ring[head])
            }
            ring[head] = v
            head = (head + 1) % capacity
            insert(v)
        }

        fun median(): Double {
            val mid = size / 2
            return if (size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
        }

        private fun insert(v: Long) {
            var pos = java.util.Arrays.binarySearch(sorted, 0, size, v)
            if (pos < 0) pos = -pos - 1
            System.arraycopy(sorted, pos, sorted, pos + 1, size - pos)
            sorted[pos] = v
            size++
        }

        private fun remove(v: Long) {
            val pos = java.util.Arrays.binarySearch(sorted, 0, size, v)
            if (pos < 0) return
            System.arraycopy(sorted, pos + 1, sorted, pos, size - pos - 1)
            size--
        }
    }
}
