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

    fun saved(log: File, since: Long): Boolean =
        tailOf(log, since)?.lineSequence()?.any { "Crash report saved to" in it && "-fml.txt" in it } == true

    /** The last [TAIL_BYTES] of [log], or null when it is missing or older than [since]. */
    fun tailOf(log: File, since: Long): String? =
        if (!log.isFile || log.lastModified() < since) null else runCatching {
            RandomAccessFile(log, "r").use { f ->
                val n = minOf(f.length(), TAIL_BYTES).toInt()
                f.seek(f.length() - n)
                ByteArray(n).also { f.readFully(it) }.toString(Charsets.UTF_8)
            }
        }.getOrNull()
}
