package com.phonelauncher.core.net

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

enum class BlockReason { HOST_NOT_ALLOWED, NOT_HTTPS }

data class BlockedHost(val host: String, val reason: BlockReason, val atEpochMs: Long)

/** The last [CAPACITY] calls the network guard stopped, kept in memory only. */
@Singleton
class BlockedHostLog @Inject constructor() {
    private val entries = ArrayDeque<BlockedHost>()

    fun record(host: String, reason: BlockReason) {
        Log.w(TAG, "Blocked $host ($reason)")
        synchronized(entries) {
            if (entries.size == CAPACITY) entries.removeFirst()
            entries.addLast(BlockedHost(host, reason, System.currentTimeMillis()))
        }
    }

    fun recent(): List<BlockedHost> = synchronized(entries) { entries.toList() }

    companion object {
        const val CAPACITY = 100
        private const val TAG = "NetworkGuard"
    }
}
