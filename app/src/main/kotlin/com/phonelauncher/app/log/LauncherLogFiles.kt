package com.phonelauncher.app.log

import java.io.File

/**
 * The launcher log on disk: `launcher.log`, and when it would pass [maxBytes], it becomes `launcher.1.log` and a
 * new `launcher.log` starts, so the log never takes more than two files of [maxBytes] each.
 */
class LauncherLogFiles(private val dir: File, private val maxBytes: Long = MAX_FILE_BYTES) {
    val current = File(dir, "launcher.log")
    val previous = File(dir, "launcher.1.log")

    @Synchronized
    fun append(line: String) {
        val bytes = (line.take(MAX_LINE_CHARS) + "\n").toByteArray()
        dir.mkdirs()
        if (current.length() > 0 && current.length() + bytes.size > maxBytes) {
            previous.delete()
            current.renameTo(previous)
        }
        current.appendBytes(bytes)
    }

    /** Oldest line first: the rotated file, then the current one. */
    @Synchronized
    fun lines(): List<String> = listOf(previous, current).filter { it.isFile }.flatMap { it.readLines() }

    /** A cheap marker that changes whenever a line is added or the files rotate. */
    @Synchronized
    fun version(): Long = current.length() * 31 + previous.length() + current.lastModified()

    @Synchronized
    fun clear() {
        current.delete()
        previous.delete()
    }

    companion object {
        const val MAX_FILE_BYTES = 1L * 1024 * 1024
        const val MAX_LINE_CHARS = 4_000
    }
}
