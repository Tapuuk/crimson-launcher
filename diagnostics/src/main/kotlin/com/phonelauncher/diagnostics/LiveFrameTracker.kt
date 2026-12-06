package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.LiveFrameStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Turns drained present timestamps into [LiveFrameStats]. FPS counts the frames of the last second.
 * Fed from the recorder's drain loop, so it never reads the frame source itself.
 */
class LiveFrameTracker(private val window: Int = LiveFrameStats.WINDOW) {
    private val frameMs = FloatArray(window)
    private val frameNs = LongArray(window)
    private var head = 0
    private var count = 0
    private var last = NO_FRAME
    private var dirty = false
    private var stalled = true

    private val _state = MutableStateFlow(LiveFrameStats.NONE.value)
    val state: StateFlow<LiveFrameStats> = _state.asStateFlow()

    fun add(timestamps: LongArray, n: Int) {
        for (i in 0 until n) {
            val t = timestamps[i]
            if (last != NO_FRAME && t > last) {
                val d = t - last
                frameNs[head] = d
                frameMs[head] = d / 1e6f
                head = (head + 1) % window
                if (count < window) count++
                dirty = true
            }
            if (last == NO_FRAME || t > last) last = t
        }
    }

    /** Publishes new stats when frames arrived since the last call, or FPS 0 once no frame came for a second. */
    fun publish(nowNs: Long) {
        val stall = last == NO_FRAME || nowNs - last > ONE_SECOND_NS
        if (!dirty && stall == stalled) return
        dirty = false
        stalled = stall
        val recent = FloatArray(count)
        val start = (head - count + window) % window
        for (i in 0 until count) recent[i] = frameMs[(start + i) % window]
        _state.value = LiveFrameStats(if (stall) 0f else fps(), recent)
    }

    private fun fps(): Float {
        var sum = 0L
        var n = 0
        while (n < count) {
            val d = frameNs[(head - 1 - n + window) % window]
            if (n > 0 && sum + d > ONE_SECOND_NS) break
            sum += d
            n++
        }
        return if (sum > 0) (n * 1e9 / sum).toFloat() else 0f
    }

    private companion object {
        const val NO_FRAME = Long.MIN_VALUE
        const val ONE_SECOND_NS = 1_000_000_000L
    }
}
