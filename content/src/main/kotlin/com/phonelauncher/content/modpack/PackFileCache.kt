package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.DownloadRequest
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Keeps the files of a modpack install that failed, named by their hash, so trying again fetches only what is
 * missing. Files move in and out, so nothing is held twice. Emptied when an install finishes or is cancelled.
 */
internal object PackFileCache {
    private const val MAX_AGE_MS = 3 * 24 * 60 * 60 * 1000L

    private fun key(request: DownloadRequest): String? =
        request.sha512?.let { "sha512-${it.lowercase()}" } ?: request.sha1?.let { "sha1-${it.lowercase()}" } ?: request.md5?.let { "md5-${it.lowercase()}" }

    /** Moves every cached file a request in [requests] asks for into place; returns how many. */
    fun restore(cache: File, requests: List<DownloadRequest>): Int {
        if (!cache.isDirectory) return 0
        prune(cache)
        var n = 0
        for (r in requests) {
            val stored = key(r)?.let { File(cache, it) }?.takeIf { it.isFile } ?: continue
            val dest = File(r.destPath)
            if (dest.isFile) continue
            dest.parentFile?.mkdirs()
            if (move(stored, dest)) n++
        }
        return n
    }

    /** Moves the finished downloads among [requests] into [cache]. */
    fun keep(cache: File, requests: List<DownloadRequest>) {
        var any = false
        for (r in requests) {
            val dest = File(r.destPath).takeIf { it.isFile } ?: continue
            val target = key(r)?.let { File(cache, it) } ?: continue
            if (!any) cache.mkdirs()
            any = true
            if (!target.isFile) move(dest, target)
        }
    }

    fun clear(cache: File) {
        cache.deleteRecursively()
    }

    private fun prune(cache: File) {
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        cache.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    private fun move(from: File, to: File): Boolean = try {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    } catch (_: java.io.IOException) {
        false
    }
}
