package com.phonelauncher.content.install

import com.phonelauncher.content.http.HttpStatusException
import com.phonelauncher.content.versions.UnknownVersionException
import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.NoSpaceLeftException
import com.phonelauncher.core.net.HttpStatusException as DownloadStatusException
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.FailureKind
import com.phonelauncher.core.model.InstallFailure
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.net.briefReason
import com.phonelauncher.core.net.isBlockedHost
import com.phonelauncher.core.net.networkHost
import com.phonelauncher.core.net.networkKind
import com.phonelauncher.content.http.SiteBusyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import java.io.IOException

enum class InstallStep(val code: String, val text: String) {
    VERSION_INFO("VERSION_INFO", "Getting game info"),
    GAME_FILES("GAME_FILES", "Downloading the game"),
    ASSETS("ASSETS", "Downloading sounds and pictures"),
    LOADER("LOADER", "Getting the mod loader"),
    LOADER_INSTALLER("LOADER_INSTALLER", "Running the mod loader installer"),
    MODPACK_FILES("MODPACK_FILES", "Downloading the modpack's files"),
    MODPACK_OVERRIDES("MODPACK_OVERRIDES", "Copying the modpack's settings"),
    MODPACK_DOWNLOAD("MODPACK_DOWNLOAD", "Downloading the modpack"),
    MODPACK_BACKUP("MODPACK_BACKUP", "Backing up the instance"),
    SAVING("SAVING", "Finishing up"),
    DONE("DONE", "Ready to play"),
}

open class InstallException(val code: String, val fallbackText: String, message: String, cause: Throwable? = null) :
    Exception(message, cause)

class NoLoaderVersionException(loader: Loader, mc: String) :
    InstallException("ERROR_NO_LOADER_VERSION", "This mod loader has no version for this game version.", "No $loader version for $mc")

class LoaderInstallerException(loader: Loader, cause: Throwable, val logTail: List<String>) :
    InstallException(
        "ERROR_LOADER_INSTALLER",
        "The mod loader installer failed.",
        "$loader installer failed: ${cause.message}\n${logTail.joinToString("\n")}",
        cause,
    )

class LoaderFilesMissingException(val missing: List<String>) :
    InstallException("ERROR_LOADER_FILES_MISSING", "The mod loader installer left out some files.", "Missing after install: $missing")

class BadInstallerException(message: String) :
    InstallException("ERROR_BAD_INSTALLER", "The mod loader installer could not be read.", message)

/** Nothing on disk is trusted without a SHA-1 or SHA-512 to check it against. */
class MissingHashException(val what: String) :
    InstallException("ERROR_NO_HASH", "A file came without a checksum, so it was not used.", "No SHA-1 or SHA-512 for $what")

class UnsafePathException(val what: String, val value: String) :
    InstallException("ERROR_UNSAFE_PATH", "A download had a bad file name, so it was not used.", "Unsafe $what: $value")

/** A step that failed on the network after [attempts] tries. */
class StepFailedException(val step: InstallStep, val attempts: Int, cause: Throwable) :
    IOException("${step.text} failed after $attempts tries: ${cause.message}", cause)

internal fun Throwable.toFailure(sink: ProgressSink? = null): InstallProgress {
    val root = (this as? StepFailedException)?.cause ?: this
    val (code, text) = when (root) {
        is InstallException -> root.code to root.fallbackText
        is HashMismatchException -> "ERROR_HASH_MISMATCH" to "A file was damaged while downloading. Try again."
        is NoSpaceLeftException -> "ERROR_NO_SPACE" to "Your phone ran out of storage. Free some space and try again."
        is UnknownVersionException -> "ERROR_UNKNOWN_VERSION" to "This game version was not found."
        is BlockedHostException -> "ERROR_BLOCKED_HOST" to "The launcher blocked a download from an unknown website."
        is HttpStatusException -> if (root.code == 400 || root.code == 404 || root.code == 410) {
            "ERROR_GONE" to "A file is no longer on its download site."
        } else {
            "ERROR_SERVER" to "A download server said no. Try again later."
        }
        is DownloadStatusException -> if (root.code == 404 || root.code == 410) {
            "ERROR_GONE" to "A file is no longer on its download site."
        } else {
            "ERROR_SERVER" to "A download server said no. Try again later."
        }
        is IOException -> "ERROR_NETWORK" to "Could not download. Check your internet and try again."
        is SerializationException -> "ERROR_SERVER" to "A download server sent a broken answer. Try again later."
        else -> "ERROR_UNKNOWN" to "Something went wrong while installing."
    }
    val where = sink?.where()
    val kind = when (code) {
        "ERROR_HASH_MISMATCH" -> FailureKind.DAMAGED
        "ERROR_NO_SPACE" -> FailureKind.SPACE
        "ERROR_BLOCKED_HOST" -> FailureKind.BLOCKED
        "ERROR_GONE" -> FailureKind.GONE
        "ERROR_SERVER" -> FailureKind.SERVER
        "ERROR_NETWORK" -> root.networkKind() ?: FailureKind.OTHER
        else -> FailureKind.OTHER
    }
    val failure = InstallFailure(
        kind = kind,
        host = root.networkHost(),
        attempts = (this as? StepFailedException)?.attempts ?: 1,
        stepCode = where?.step?.code,
        stepText = where?.step?.text,
        doneFiles = where?.progress?.doneFiles ?: 0,
        totalFiles = where?.progress?.totalFiles,
        doneBytes = where?.progress?.doneBytes ?: 0,
        httpCode = (root as? HttpStatusException)?.code ?: (root as? DownloadStatusException)?.code,
        resumable = code == "ERROR_NETWORK" || code == "ERROR_SERVER",
    )
    return InstallProgress(
        stepCode = code,
        step = text,
        doneBytes = 0,
        totalBytes = null,
        doneFiles = 0,
        totalFiles = null,
        finished = true,
        error = toString(),
        failure = failure,
    )
}

/** Whether running the step again could fix [e]: a network or server trouble, not a bad file, a full phone or a blocked host. */
internal fun Throwable.isTransient(): Boolean = when {
    this is HashMismatchException || this is NoSpaceLeftException || isBlockedHost() -> false
    this is SiteBusyException -> false
    this is HttpStatusException -> code == 408 || code == 429 || code >= 500
    this is DownloadStatusException -> retryable
    this is IOException -> true
    else -> false
}

/**
 * Turns phases and download progress into [InstallProgress] events. [retrying] runs a step again, up to
 * [MAX_RETRIES] times with a growing wait, when it fails on the network; files already downloaded are skipped by the
 * downloader, so a retry carries on from where the step stopped. Writes one line to the launcher log per step.
 */
class ProgressSink(
    private val downloader: Downloader,
    private val waitMs: (retry: Int) -> Long = { BACKOFF_MS.getOrElse(it - 1) { BACKOFF_MS.last() } },
    private val nowNanos: () -> Long = System::nanoTime,
    private val emit: suspend (InstallProgress) -> Unit,
) {
    class Where(val step: InstallStep, val progress: InstallProgress?)

    @Volatile private var current: InstallStep? = null
    @Volatile private var last: InstallProgress? = null

    /** The step that is running or failed last, and how far its download got. */
    fun where(): Where? = current?.let { Where(it, last?.takeIf { p -> p.stepCode == it.code }) }

    private suspend fun send(p: InstallProgress) {
        last = p
        emit(p)
    }

    suspend fun step(step: InstallStep, finished: Boolean = false) {
        current = step
        send(InstallProgress(step.code, step.text, 0, null, 0, null, finished = finished))
    }

    /** Says how many files the step will fetch, before the first of them is asked for. */
    suspend fun expect(step: InstallStep, files: Int) {
        current = step
        send(InstallProgress(step.code, step.text, 0, null, 0, files))
    }

    suspend fun download(step: InstallStep, requests: List<DownloadRequest>, parallelism: Int = 8) {
        step(step)
        if (requests.isEmpty()) return
        val started = nowNanos()
        var end: DownloadProgress? = null
        downloader.downloadAll(requests, parallelism).collect { p ->
            end = p
            send(InstallProgress(step.code, step.text, p.doneBytes, p.totalBytes, p.doneFiles, p.totalFiles))
        }
        LauncherLog.i("install", "${step.text}: ${end?.doneFiles ?: 0} files, ${formatBytes(end?.doneBytes ?: 0)} in ${seconds(started)}")
    }

    suspend fun <T> retrying(step: InstallStep, block: suspend () -> T): T {
        val started = nowNanos()
        var retries = 0
        while (true) {
            try {
                return block().also { LauncherLog.i("install", "${step.text} took ${seconds(started)}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!e.isTransient()) {
                    LauncherLog.w("install", "${step.text} failed after ${seconds(started)}", e)
                    throw e
                }
                if (retries >= MAX_RETRIES) {
                    LauncherLog.w("install", "${step.text} failed after ${retries + 1} tries and ${seconds(started)}: ${e.briefReason()}")
                    throw StepFailedException(step, retries + 1, e)
                }
                retries++
                val wait = waitMs(retries)
                LauncherLog.w("install", "${step.text} failed (${e.briefReason()}), retry $retries of $MAX_RETRIES in ${wait / 1000}s")
                delay(wait)
            }
        }
    }

    private fun seconds(startedNanos: Long) = "%.1fs".format((nowNanos() - startedNanos) / 1e9)

    companion object {
        const val MAX_RETRIES = 3
        val BACKOFF_MS = listOf(2_000L, 5_000L, 10_000L)

        internal fun formatBytes(bytes: Long): String = when {
            bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
            bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
