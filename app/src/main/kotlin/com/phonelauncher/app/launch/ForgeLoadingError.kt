package com.phonelauncher.app.launch

import java.io.File
import java.io.RandomAccessFile

/**
 * Forge 1.13 and later keeps the game running on its "Error loading mods" screen. Before that it writes
 * `crash-<time>-fml.txt` and logs "Crash report saved to" with that name. This reads only the end of the log, so a
 * long session costs nothing, and ignores a log older than [since].
 */
internal object ForgeLoadingError {
    private const val TAIL_BYTES = 256 * 1024L

    fun saved(log: File, since: Long): Boolean = tailOf(log, since)?.let(::savedIn) == true

    fun savedIn(tail: String): Boolean = tail.lineSequence().any { "Crash report saved to" in it && "-fml.txt" in it }

    /** The last [TAIL_BYTES] of [log], or null when it is missing or older than [since]. */
    fun tailOf(log: File, since: Long): String? =
        if (!log.isFile || log.lastModified() < since) null else runCatching {
            RandomAccessFile(log, "r").use { f ->
                val n = minOf(f.length(), TAIL_BYTES).toInt()
                f.seek(f.length() - n)
                ByteArray(n).also { f.readFully(it) }.toString(Charsets.UTF_8)
            }
        }.getOrNull()

    data class Verdict(val forgeError: Boolean = false, val heapExhausted: Boolean = false)

    /** Checks the log's tail for both errors in one read, and reads it again only once the log has changed. */
    class TailWatch(private val log: File, private val since: Long) {
        private var stamp: Pair<Long, Long>? = null
        private var last = Verdict()

        internal var reads = 0
            private set

        fun read(): Verdict {
            val now = log.length() to log.lastModified()
            if (now == stamp) return last
            stamp = now
            reads++
            val tail = tailOf(log, since)
            last = if (tail == null) Verdict() else Verdict(savedIn(tail), HeapExhausted.thrownIn(tail))
            return last
        }
    }
}
