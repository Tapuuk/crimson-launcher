package com.phonelauncher.core.net

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.HostUnreachableException
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.NoSpaceLeftException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

class HttpStatusException(
    val code: Int,
    val url: String,
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
) : IOException("HTTP $code for $url")

class CorruptArchiveException(
    val url: String,
    val file: String,
    cause: Throwable? = null,
) : IOException("$file from $url is not a valid jar", cause)

/**
 * Downloads into `<dest>.part` and renames it into place only after the size and hash check, so a
 * file at the destination path is always complete. A leftover `.part` is resumed with Range + If-Range,
 * using the ETag or Last-Modified saved in `<dest>.part.validator`; without one it starts over.
 */
@Singleton
class DownloaderImpl internal constructor(
    private val client: OkHttpClient,
    private val io: CoroutineDispatcher,
    private val maxAttempts: Int,
    private val baseBackoffMs: Long,
    private val openPart: (File, Boolean) -> OutputStream = ::FileOutputStream,
) : Downloader {

    @Inject
    constructor(client: OkHttpClient, @IoDispatcher io: CoroutineDispatcher) :
        this(client, io, maxAttempts = 4, baseBackoffMs = 1_000)

    private val locks = Array(64) { Mutex() }

    override suspend fun download(request: DownloadRequest): File = withContext(io) { fetch(request) {} }

    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> =
        channelFlow {
            require(parallelism >= 1) { "parallelism must be at least 1" }
            val totalBytes = if (requests.all { it.sizeBytes != null }) requests.sumOf { it.sizeBytes!! } else null
            val doneFiles = AtomicInteger()
            val doneBytes = AtomicLong()
            val emitLock = Any()
            fun emitProgress(current: String?) = synchronized(emitLock) {
                trySend(DownloadProgress(doneFiles.get(), requests.size, doneBytes.get(), totalBytes, current))
            }

            emitProgress(null)
            val gate = Semaphore(parallelism)
            coroutineScope {
                for (request in requests) {
                    launch(io) {
                        gate.withPermit {
                            val name = File(request.destPath).name
                            var counted = 0L
                            fetch(request) { bytes ->
                                doneBytes.addAndGet(bytes - counted)
                                counted = bytes
                                emitProgress(name)
                            }
                            doneFiles.incrementAndGet()
                            emitProgress(name)
                        }
                    }
                }
            }
            emitProgress(null)
        }.buffer(Channel.CONFLATED)

    private suspend fun fetch(request: DownloadRequest, onBytes: (Long) -> Unit): File {
        val dest = File(request.destPath)
        return lockFor(dest).withLock {
            if (dest.isFile) {
                if (isPresent(request, dest)) {
                    onBytes(dest.length())
                    return dest
                }
                dest.delete()
            }
            dest.parentFile?.mkdirs()
            fetchWithRetries(request, dest, onBytes)
        }
    }

    private suspend fun fetchWithRetries(request: DownloadRequest, dest: File, onBytes: (Long) -> Unit): File {
        val part = File(dest.path + ".part")
        val mirrors = request.mirrors.filter { it != request.url }
        var primaryError: Exception? = null
        for ((index, url) in (listOf(request.url) + mirrors).withIndex()) {
            val last = index == mirrors.size
            try {
                return fetchFrom(if (index == 0) request else request.copy(url = url), dest, part, onBytes, hasFallback = !last, viaMirror = index > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (index == 0) primaryError = e
                if (last || (index == 0 && !canFallBack(e))) {
                    if (primaryError != null && primaryError !== e) {
                        if (canFallBack(e)) {
                            primaryError.addSuppressed(e)
                            throw primaryError
                        }
                        e.addSuppressed(primaryError)
                    }
                    throw e
                }
                discard(part)
                logFallback(if (index == 0) request.url else mirrors[index - 1], mirrors[index], e)
            }
        }
        throw IllegalStateException("No URL to download ${request.url}")
    }

    private suspend fun fetchFrom(
        request: DownloadRequest,
        dest: File,
        part: File,
        onBytes: (Long) -> Unit,
        hasFallback: Boolean,
        viaMirror: Boolean,
    ): File {
        var attempt = 0
        var restartedAfterMismatch = false
        while (true) {
            var resumed = false
            try {
                resumed = try {
                    transfer(request, part, onBytes)
                } catch (e: IOException) {
                    throw e.asUnreachable(request.url.hostOf())
                }
                verify(request, dest, part)
                if (viaMirror && expectedHashes(request).isEmpty()) verifyJar(request, dest, part)
                moveIntoPlace(part, dest)
                validatorFile(part).delete()
                return dest
            } catch (e: CancellationException) {
                throw e
            } catch (e: HashMismatchException) {
                if (!resumed || restartedAfterMismatch) throw e
                restartedAfterMismatch = true
            } catch (e: NoSpaceLeftException) {
                // Kept for a resume, the part would hold the space the user has to free first.
                discard(part)
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // A connect that failed on every address is likely to fail again, so it counts for two attempts.
                attempt += if (e is HostUnreachableException) 2 else 1
                if (!isRetryable(e) || attempt >= maxAttempts || (hasFallback && canFallBack(e))) throw e
                val exponential = baseBackoffMs shl (attempt - 1).coerceAtMost(5)
                val wait = ((e as? HttpStatusException)?.retryAfterMs ?: exponential).coerceAtMost(MAX_BACKOFF_MS)
                LauncherLog.w("download", "Retry ${request.url.hostOf()} ${File(request.destPath).name} in ${wait / 1000.0}s: ${e.briefReason()}")
                delay(wait)
            }
        }
    }

    /** Only a host that can't be reached, or that refuses us, hands over to a mirror; a missing or damaged file does not. */
    private fun canFallBack(e: Exception): Boolean = when {
        e is HostUnreachableException -> true
        e is HttpStatusException -> e.code == 403 || e.code == 451 || e.code in 500..599
        else -> false
    }

    private val loggedFallbacks = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun logFallback(from: String, to: String, e: Exception) {
        if (loggedFallbacks.add(from.hostOf() + ">" + to.hostOf())) {
            LauncherLog.w("download", "${from.hostOf()} failed (${e.briefReason()}), trying mirror ${to.hostOf()}")
        }
    }

    private fun verifyJar(request: DownloadRequest, dest: File, part: File) {
        if (!dest.name.endsWith(".jar")) return
        try {
            java.util.zip.ZipFile(part).close()
        } catch (e: java.util.zip.ZipException) {
            discard(part)
            throw CorruptArchiveException(request.url.hostOf(), dest.name, e)
        }
    }

    /** Fills [part]; returns true when it kept bytes from an earlier attempt. */
    private suspend fun transfer(request: DownloadRequest, part: File, onBytes: (Long) -> Unit): Boolean {
        val validatorFile = validatorFile(part)
        val size = request.sizeBytes
        var offset = if (part.isFile) part.length() else 0L
        val validator = validatorFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        if (offset > 0 && (validator == null || (size != null && offset > size))) {
            discard(part)
            offset = 0
        }
        if (size != null && offset > 0 && offset == size) {
            onBytes(offset)
            return true
        }

        val builder = Request.Builder()
            .url(request.url)
            // Without this OkHttp asks for gzip, and Range offsets would then count compressed bytes.
            .header("Accept-Encoding", "identity")
        if (offset > 0) {
            builder.header("Range", "bytes=$offset-")
            builder.header("If-Range", validator!!)
        }

        return client.newCall(builder.build()).executeCancellable { response ->
            val append = when (val code = response.code) {
                206 -> {
                    if (offset == 0L || contentRangeStart(response.header("Content-Range")) != offset) {
                        discard(part)
                        throw IOException("Server resumed ${request.url} at the wrong offset")
                    }
                    true
                }
                in 200..299 -> false
                416 -> {
                    if (offset > 0 && contentRangeTotal(response.header("Content-Range")) == offset) {
                        onBytes(offset)
                        return@executeCancellable true
                    }
                    discard(part)
                    throw IOException("Server refused to resume ${request.url}")
                }
                429, 503 -> throw HttpStatusException(code, request.url, retryable = true, retryAfterMs = retryAfterMs(response))
                408, in 500..599 -> throw HttpStatusException(code, request.url, retryable = true)
                else -> throw HttpStatusException(code, request.url, retryable = false)
            }
            if (!append) {
                val newValidator = response.header("ETag")?.takeUnless { it.startsWith("W/") } ?: response.header("Last-Modified")
                if (newValidator != null) validatorFile.writeText(newValidator) else validatorFile.delete()
            }
            var written = if (append) offset else 0L
            onBytes(written)
            openPart(part, append).use { out ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        try {
                            out.write(buffer, 0, n)
                        } catch (e: IOException) {
                            throw if (isDiskFull(e)) NoSpaceLeftException(request.destPath, e) else e
                        }
                        written += n
                        onBytes(written)
                    }
                }
            }
            if (size != null && written != size) {
                // A pack's listed size can be off by a byte while its hash is right; the hash decides a file that is longer.
                val hashDecides = written > size && expectedHashes(request).isNotEmpty()
                if (!hashDecides) {
                    if (written > size) discard(part)
                    throw IOException("Expected $size bytes for ${request.url}, got $written")
                }
            }
            append
        }
    }

    private fun verify(request: DownloadRequest, dest: File, part: File) {
        val expected = expectedHashes(request)
        if (expected.isEmpty()) return
        val actual = hashes(part, expected.keys)
        for ((algorithm, hash) in expected) {
            if (!actual.getValue(algorithm).equals(hash, ignoreCase = true)) {
                discard(part)
                throw HashMismatchException(dest.path, hash, actual.getValue(algorithm))
            }
        }
    }

    private fun isPresent(request: DownloadRequest, dest: File): Boolean {
        val expected = expectedHashes(request)
        if (expected.isNotEmpty()) {
            val actual = hashes(dest, expected.keys)
            return expected.all { (algorithm, hash) -> actual.getValue(algorithm).equals(hash, ignoreCase = true) }
        }
        return request.sizeBytes != null && dest.length() == request.sizeBytes
    }

    private fun validatorFile(part: File) = File(part.path + ".validator")

    private fun discard(part: File) {
        part.delete()
        validatorFile(part).delete()
    }

    private fun moveIntoPlace(part: File, dest: File) {
        try {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun lockFor(dest: File): Mutex = locks[(dest.absolutePath.hashCode() and Int.MAX_VALUE) % locks.size]

    private fun isRetryable(e: Exception): Boolean = when {
        e is HashMismatchException -> false
        e is NoSpaceLeftException -> false
        e is CorruptArchiveException -> false
        e.isBlockedHost() -> false
        e is HttpStatusException -> e.retryable
        else -> e is IOException
    }

    private companion object {
        fun String.hostOf(): String = runCatching { java.net.URI(this).host }.getOrNull() ?: this

        const val BUFFER_SIZE = 64 * 1024
        const val MAX_BACKOFF_MS = 30_000L

        /** Android and Linux name ENOSPC in the message; Java has no type for it. */
        fun isDiskFull(e: IOException): Boolean =
            generateSequence<Throwable>(e) { it.cause }.any { t -> t.message?.let { "ENOSPC" in it || "No space left" in it } == true }

        fun expectedHashes(request: DownloadRequest): Map<String, String> = buildMap {
            request.sha1?.let { put("SHA-1", it) }
            request.sha512?.let { put("SHA-512", it) }
            request.md5?.let { put("MD5", it) }
        }

        fun hashes(file: File, algorithms: Set<String>): Map<String, String> {
            val digests = algorithms.associateWith { MessageDigest.getInstance(it) }
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digests.values.forEach { it.update(buffer, 0, n) }
                }
            }
            return digests.mapValues { (_, d) -> d.digest().joinToString("") { "%02x".format(it) } }
        }

        fun contentRangeStart(header: String?): Long? =
            header?.removePrefix("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull()

        fun contentRangeTotal(header: String?): Long? = header?.substringAfterLast('/')?.trim()?.toLongOrNull()

        fun retryAfterMs(response: Response): Long? {
            val value = response.header("Retry-After") ?: return null
            value.trim().toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
            val date = response.headers.getDate("Retry-After") ?: return null
            return (date.time - System.currentTimeMillis()).coerceAtLeast(0)
        }
    }
}

/** Blocking execute that cancels the HTTP call when the coroutine is cancelled. Call on an IO thread. */
private suspend fun <T> Call.executeCancellable(block: (Response) -> T): T = coroutineScope {
    val call = this@executeCancellable
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        call.execute().use(block)
    } finally {
        watcher.cancel()
    }
}
