package com.phonelauncher.app.share

import java.io.File
import java.io.IOException

/** What sits in the share folder stays for [KEEP_MS] after it was written, since a share target may still be reading it. */
object ShareFiles {
    const val KEEP_MS = 60 * 60_000L
    private val ZIP_SUFFIXES = listOf(".zip", ".mrpack", ".part")
    private const val SCREENSHOTS = "screenshots"

    /** Deletes older exported games, world zips and screenshot shares. */
    fun prune(shareDir: File, now: Long) {
        shareDir.listFiles { f -> f.isFile && ZIP_SUFFIXES.any { f.name.endsWith(it) } && now - f.lastModified() > KEEP_MS }
            .orEmpty()
            .forEach { it.delete() }
        File(shareDir, SCREENSHOTS).listFiles { f -> now - f.lastModified() > KEEP_MS }
            .orEmpty()
            .forEach { it.deleteRecursively() }
    }

    /** A new folder for one screenshot share, so earlier shares are left for their targets. */
    fun newScreenshotsDir(shareDir: File, now: Long): File {
        prune(shareDir, now)
        val parent = File(shareDir, SCREENSHOTS).apply { mkdirs() }
        for (n in 0 until 1000) {
            val dir = File(parent, "$now-$n")
            if (!dir.exists() && dir.mkdir()) return dir
        }
        throw IOException("No free share folder in $parent")
    }
}
