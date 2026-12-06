package com.phonelauncher.app.domain

/**
 * Lets a download's progress through at most once per [intervalMs], since the bytes come in 8 KB at a time. The first
 * update and a [last] one always get through.
 */
class ProgressThrottle(private val intervalMs: Long = 200L, private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var lastMs = 0L
    private var started = false

    @Synchronized
    fun pass(last: Boolean = false): Boolean {
        val now = nowMs()
        if (started && !last && now - lastMs < intervalMs) return false
        started = true
        lastMs = now
        return true
    }
}

/** True for the update that ends a download of [total] bytes, when the total is known. */
fun finished(done: Long, total: Long?): Boolean = total != null && total > 0 && done >= total
