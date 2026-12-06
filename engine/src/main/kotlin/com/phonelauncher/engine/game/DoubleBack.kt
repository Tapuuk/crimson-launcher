package com.phonelauncher.engine.game

/** Tells a second Back that follows the first within [windowMs] from two separate ones. */
class DoubleBack(private val windowMs: Long = WINDOW_MS) {
    private var lastAt = NONE

    /** True when this Back is the second of a pair; the pair is then spent, so a third Back starts a new one. */
    fun onBack(nowMs: Long): Boolean {
        val second = lastAt != NONE && nowMs - lastAt in 0..windowMs
        lastAt = if (second) NONE else nowMs
        return second
    }

    companion object {
        const val WINDOW_MS = 400L
        private const val NONE = Long.MIN_VALUE
    }
}
