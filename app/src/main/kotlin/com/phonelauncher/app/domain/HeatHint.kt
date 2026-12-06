package com.phonelauncher.app.domain

import com.phonelauncher.core.model.SessionSummary
import kotlin.math.ceil

/** A suggestion to lower the max framerate after a session in which the phone throttled itself to cool down. */
data class HeatHint(val sessionDir: String, val throttledMs: Long, val suggestedMaxFps: Int) {
    companion object {
        val STEPS = listOf(60, 45, 30)
        const val MIN_THROTTLED_MS = 30_000L
        const val MIN_THROTTLED_SHARE = 0.1

        /**
         * The hint for [newest], or null when it didn't run hot, was dismissed, or no step sits below both the current
         * limit and the FPS the session actually reached, since a limit above that would change nothing.
         */
        fun of(newest: SessionSummary?, maxFps: Int?, dismissedFor: String?): HeatHint? {
            val stats = newest?.stats ?: return null
            if (newest.dirPath == dismissedFor) return null
            if (stats.throttledMs < MIN_THROTTLED_MS || stats.throttledMs < stats.durationMs * MIN_THROTTLED_SHARE) return null
            val ceiling = minOf(maxFps ?: Int.MAX_VALUE, ceil(stats.avgFps).toInt())
            val step = STEPS.firstOrNull { it < ceiling } ?: return null
            return HeatHint(newest.dirPath, stats.throttledMs, step)
        }
    }
}
