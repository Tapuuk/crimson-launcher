package com.phonelauncher.engine.frames

import com.phonelauncher.core.model.LiveFrameStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File

/**
 * Live FPS and frame times read from the newest entries of the frame ring, without consuming them, so the
 * launcher's recording drains the same frames. Polls only while collected.
 */
object RingLiveStats {
    private const val POLL_MS = 250L
    private const val ONE_SECOND_NS = 1_000_000_000L

    fun flow(ring: File, nowNs: () -> Long = System::nanoTime): Flow<LiveFrameStats> = flow {
        val buf = LongArray(LiveFrameStats.WINDOW + 1)
        var source: NativeFrameTimeSource? = null
        try {
            while (true) {
                if (source == null) source = runCatching { NativeFrameTimeSource.open(ring) }.getOrNull()
                val n = source?.peek(buf) ?: 0
                val stats = stats(buf, n, nowNs())
                val max = source?.heapMaxBytes() ?: 0
                emit(if (max > 0) LiveFrameStats(stats.fps, stats.recentFrameMs, source!!.heapUsedBytes(), max) else stats)
                delay(POLL_MS)
            }
        } finally {
            source?.close()
        }
    }.distinctUntilChanged { a, b ->
        a.fps == b.fps && a.heapUsedBytes == b.heapUsedBytes && a.heapMaxBytes == b.heapMaxBytes && a.recentFrameMs.contentEquals(b.recentFrameMs)
    }.flowOn(Dispatchers.IO)

    /**
     * Frame times between the [n] timestamps in [ts], oldest first, and FPS over the newest second of them, as the
     * session's own live stats count it; FPS is 0 once no frame came for a second.
     */
    fun stats(ts: LongArray, n: Int, nowNs: Long): LiveFrameStats {
        if (n < 2) return LiveFrameStats(0f, FloatArray(0))
        val recent = FloatArray(n - 1) { (ts[it + 1] - ts[it]) / 1e6f }
        if (nowNs - ts[n - 1] > ONE_SECOND_NS) return LiveFrameStats(0f, recent)
        var sum = 0L
        var count = 0
        for (i in n - 1 downTo 1) {
            val d = ts[i] - ts[i - 1]
            if (count > 0 && sum + d > ONE_SECOND_NS) break
            sum += d
            count++
        }
        return LiveFrameStats(if (sum > 0) (count * 1e9 / sum).toFloat() else 0f, recent)
    }
}
