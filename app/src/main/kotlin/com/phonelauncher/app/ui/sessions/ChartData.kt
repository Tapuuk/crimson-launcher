package com.phonelauncher.app.ui.sessions

import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Points on the session's time axis: x in seconds from session start, NaN y for a gap. */
class Series(val xs: FloatArray, val ys: FloatArray) {
    val size: Int get() = xs.size

    fun maxY(): Float {
        var m = Float.NaN
        for (v in ys) if (!v.isNaN() && (m.isNaN() || v > m)) m = v
        return if (m.isNaN()) 0f else m
    }
}

enum class MarkerKind { FIRST_FRAME, LOW_MEMORY, THERMAL, BACKGROUND, FIX }

data class Marker(val xS: Float, val kind: MarkerKind)

/** One event on the time axis, for the scrub readout. */
data class TimelineEvent(val xS: Float, val event: SessionEvent)

/** Per-bucket frame times over [fromS]..[toS]: average and worst. A bucket a long frame only passes through shows that frame. */
class FrameBuckets(val fromS: Double, val toS: Double, val avgMs: Series, val worstMs: Series)

/** What the lanes draw for one visible range. */
class LaneData(
    val fromS: Double,
    val toS: Double,
    val frames: FrameBuckets,
    val heapMb: Series?,
    val thermal: Series?,
    val cpuMaxMhz: Series?,
    val cpuAvgMhz: Series?,
)

/** Every series at one moment of the session; null where nothing was recorded. */
data class Readout(
    val tS: Double,
    val frameMs: Float?,
    val heapMb: Float?,
    val heapMaxMb: Float?,
    val thermal: Int?,
    val cpuMaxMhz: Float?,
    val cpuAvgMhz: Float?,
    val nearestEvent: TimelineEvent?,
)

/**
 * A whole session at full resolution, built once off the main thread. [lanes] re-buckets any visible
 * range from the full data, so zooming never loses a single long frame.
 */
class SessionTimeline internal constructor(
    val durationS: Double,
    /** Frame present times in ns since the session start, ascending. */
    private val frameNs: LongArray,
    private val perfXs: FloatArray,
    private val heapMb: FloatArray?,
    val heapMaxMb: Float?,
    private val thermal: FloatArray?,
    private val cpuMaxMhz: FloatArray?,
    private val cpuAvgMhz: FloatArray?,
    val markers: List<Marker>,
    val events: List<TimelineEvent>,
) {
    val hasHeap: Boolean get() = heapMb != null
    val hasThermal: Boolean get() = thermal != null
    val hasCpu: Boolean get() = cpuMaxMhz != null

    val cpuTopMhz: Float = cpuMaxMhz?.let { Series(perfXs, it).maxY() } ?: 0f

    fun lanes(fromS: Double, toS: Double, buckets: Int): LaneData = LaneData(
        fromS = fromS,
        toS = toS,
        frames = ChartData.bucketFrames(frameNs, fromS, toS, buckets),
        heapMb = heapMb?.let { ChartData.bucketSamples(perfXs, it, fromS, toS, buckets) },
        thermal = thermal?.let { ChartData.bucketSamples(perfXs, it, fromS, toS, buckets) },
        cpuMaxMhz = cpuMaxMhz?.let { ChartData.bucketSamples(perfXs, it, fromS, toS, buckets) },
        cpuAvgMhz = cpuAvgMhz?.let { ChartData.bucketSamples(perfXs, it, fromS, toS, buckets) },
    )

    fun readout(tS: Double): Readout {
        val i = nearestSample(tS)
        fun at(a: FloatArray?): Float? = if (a == null || i < 0) null else a[i].takeUnless { it.isNaN() }
        return Readout(
            tS = tS,
            frameMs = frameAt(tS),
            heapMb = at(heapMb),
            heapMaxMb = heapMaxMb,
            thermal = at(thermal)?.toInt(),
            cpuMaxMhz = at(cpuMaxMhz),
            cpuAvgMhz = at(cpuAvgMhz),
            nearestEvent = events.minByOrNull { abs(it.xS - tS) },
        )
    }

    /** The frame on screen at [tS]: the gap between the presents around it. */
    private fun frameAt(tS: Double): Float? {
        if (frameNs.size < 2) return null
        val t = (tS * 1e9).toLong()
        val k = ChartData.upperBound(frameNs, t) - 1
        if (k < 0 || k >= frameNs.size - 1) return null
        return (frameNs[k + 1] - frameNs[k]) / 1e6f
    }

    private fun nearestSample(tS: Double): Int {
        if (perfXs.isEmpty()) return -1
        var lo = 0
        var hi = perfXs.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (perfXs[mid] < tS) lo = mid + 1 else hi = mid
        }
        return if (lo > 0 && abs(perfXs[lo - 1] - tS) <= abs(perfXs[lo] - tS)) lo - 1 else lo
    }
}

object ChartData {
    /** Shortest visible range when zoomed in. */
    const val MIN_SPAN_S = 0.25

    fun build(frames: LongArray, perf: List<PerfSample>, events: List<SessionEvent>): SessionTimeline {
        var t0 = Long.MAX_VALUE
        var end = Long.MIN_VALUE
        fun see(t: Long) {
            if (t < t0) t0 = t
            if (t > end) end = t
        }
        if (frames.isNotEmpty()) {
            see(frames.first())
            see(frames.last())
        }
        if (perf.isNotEmpty()) {
            see(perf.first().monoNanos)
            see(perf.last().monoNanos)
        }
        events.forEach { see(it.monoNanos) }
        if (t0 == Long.MAX_VALUE) {
            t0 = 0
            end = 0
        }
        val mb = 1024f * 1024f
        val perfXs = FloatArray(perf.size) { (perf[it].monoNanos - t0) / 1e9f }
        fun lane(value: (PerfSample) -> Float?): FloatArray? {
            var any = false
            val ys = FloatArray(perf.size) { i -> value(perf[i])?.also { any = true } ?: Float.NaN }
            return ys.takeIf { any }
        }
        return SessionTimeline(
            durationS = max(1.0, (end - t0) / 1e9),
            frameNs = LongArray(frames.size) { frames[it] - t0 },
            perfXs = perfXs,
            heapMb = lane { it.heapUsedBytes?.div(mb) },
            heapMaxMb = perf.maxOfOrNull { it.heapMaxBytes ?: -1L }?.takeIf { it > 0 }?.div(mb),
            thermal = lane { it.thermalStatus?.toFloat() },
            cpuMaxMhz = lane { s -> s.cpuFreqKhz.maxOfOrNull { it ?: -1L }?.takeIf { it > 0 }?.div(1000f) },
            cpuAvgMhz = lane { s ->
                val known = s.cpuFreqKhz.filterNotNull()
                if (known.isEmpty()) null else known.average().toFloat() / 1000f
            },
            markers = markers(events, t0),
            events = events.filter { it !is SessionEvent.Note }.map { TimelineEvent((it.monoNanos - t0) / 1e9f, it) },
        )
    }

    fun markers(events: List<SessionEvent>, t0: Long): List<Marker> = events.mapNotNull { e ->
        val kind = when (e) {
            is SessionEvent.FirstFrame -> MarkerKind.FIRST_FRAME
            is SessionEvent.LowMemory -> MarkerKind.LOW_MEMORY
            is SessionEvent.TrimMemory -> if (e.level >= 15) MarkerKind.LOW_MEMORY else null
            is SessionEvent.ThermalStatus -> if (e.status >= 2) MarkerKind.THERMAL else null
            is SessionEvent.AppBackground -> MarkerKind.BACKGROUND
            is SessionEvent.FixApplied -> MarkerKind.FIX
            else -> null
        }
        kind?.let { Marker((e.monoNanos - t0) / 1e9f, it) }
    }

    /**
     * Buckets frame gaps over [fromS]..[toS]. Gap k runs from frame k to frame k+1 and counts as the
     * worst in every bucket it overlaps; its average goes to the bucket its frame ends in. A bucket with
     * no frame ending in it but under a long frame takes that frame's time. Cost: frames in range + buckets.
     */
    fun bucketFrames(frameNs: LongArray, fromS: Double, toS: Double, buckets: Int): FrameBuckets {
        val xs = FloatArray(buckets) { (fromS + (it + 0.5) * (toS - fromS) / buckets).toFloat() }
        val worst = FloatArray(buckets) { Float.NaN }
        val sum = FloatArray(buckets)
        val count = IntArray(buckets)
        if (frameNs.size >= 2 && toS > fromS && buckets > 0) {
            val from = (fromS * 1e9).toLong()
            val to = (toS * 1e9).toLong()
            val width = (to - from).toDouble() / buckets
            val first = (upperBound(frameNs, from) - 1).coerceAtLeast(0)
            val last = (lowerBound(frameNs, to) - 1).coerceAtMost(frameNs.size - 2)
            for (k in first..last) {
                val s = frameNs[k]
                val e = frameNs[k + 1]
                if (e <= s || e <= from || s >= to) continue
                val ms = (e - s) / 1e6f
                val b0 = floor((max(s, from) - from) / width).toInt().coerceIn(0, buckets - 1)
                val b1 = (ceil((minOf(e, to) - from) / width).toInt() - 1).coerceIn(b0, buckets - 1)
                for (b in b0..b1) if (worst[b].isNaN() || ms > worst[b]) worst[b] = ms
                if (e < to) {
                    val be = floor((e - from) / width).toInt().coerceIn(0, buckets - 1)
                    sum[be] += ms
                    count[be]++
                }
            }
        }
        val avg = FloatArray(buckets) { if (count[it] > 0) sum[it] / count[it] else worst[it] }
        return FrameBuckets(fromS, toS, Series(xs, avg), Series(xs.copyOf(), worst))
    }

    /**
     * Samples in [fromS]..[toS], plus one either side so lines reach the edges. When there are more
     * than [buckets], each bucket keeps its highest value.
     */
    fun bucketSamples(xs: FloatArray, ys: FloatArray, fromS: Double, toS: Double, buckets: Int): Series {
        if (xs.isEmpty()) return Series(FloatArray(0), FloatArray(0))
        var i0 = lowerBound(xs, fromS)
        var i1 = lowerBound(xs, toS)
        if (i0 > 0) i0--
        if (i1 < xs.size) i1++
        val n = i1 - i0
        if (n <= buckets + 2) return Series(xs.copyOfRange(i0, i1), ys.copyOfRange(i0, i1))
        val outX = FloatArray(buckets)
        val outY = FloatArray(buckets) { Float.NaN }
        val width = (toS - fromS) / buckets
        for (b in 0 until buckets) outX[b] = (fromS + (b + 0.5) * width).toFloat()
        for (i in i0 until i1) {
            val v = ys[i]
            if (v.isNaN()) continue
            val b = floor((xs[i] - fromS) / width).toInt().coerceIn(0, buckets - 1)
            if (outY[b].isNaN() || v > outY[b]) outY[b] = v
        }
        return Series(outX, outY)
    }

    /** First index whose value is > [v]. */
    fun upperBound(a: LongArray, v: Long): Int {
        var lo = 0
        var hi = a.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (a[mid] <= v) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** First index whose value is >= [v]. */
    fun lowerBound(a: LongArray, v: Long): Int {
        var lo = 0
        var hi = a.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (a[mid] < v) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun lowerBound(a: FloatArray, v: Double): Int {
        var lo = 0
        var hi = a.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (a[mid] < v) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
