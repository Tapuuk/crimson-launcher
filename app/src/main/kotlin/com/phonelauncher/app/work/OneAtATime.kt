package com.phonelauncher.app.work

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Starts a job only when none is running, checking and starting as one step: [start] has to leave [busy] true
 * before it returns, so a second caller waiting on the lock sees the first job and is turned away.
 */
class OneAtATime {
    private val lock = Mutex()

    /** [start]'s result, or null without calling it when [busy] says a job is already running. */
    suspend fun <T : Any> startUnlessBusy(busy: suspend () -> Boolean, start: suspend () -> T): T? = lock.withLock {
        if (busy()) null else start()
    }
}
