package com.phonelauncher.app.launch

import java.io.File

/**
 * A worker thread that dies of a full heap leaves the game alive and drawing, stuck on a loading screen such as
 * "Preparing spawn area" that never finishes, so no exit or silence ever shows it. The error is in the log.
 */
internal object HeapExhausted {
    private val FULL = Regex("java\\.lang\\.OutOfMemoryError: (?:Java heap space|GC overhead limit exceeded)")

    fun thrown(log: File, since: Long): Boolean = ForgeLoadingError.tailOf(log, since)?.let(::thrownIn) == true

    fun thrownIn(tail: String): Boolean = FULL.containsMatchIn(tail)
}
