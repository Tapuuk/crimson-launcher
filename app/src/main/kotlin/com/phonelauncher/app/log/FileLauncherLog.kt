package com.phonelauncher.app.log

import android.content.Context
import android.util.Log
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.ui.logs.LogExport
import com.phonelauncher.app.ui.logs.LogRedactor
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherLogSink
import com.phonelauncher.core.model.LogSeverity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** One line of the launcher log: `[2026-11-21 12:34:56] [Launcher/INFO]: tag: message`, which the log viewer reads as a level. */
fun launcherLogLine(epochMs: Long, severity: LogSeverity, tag: String, message: String): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(epochMs))
    return "[$time] [Launcher/${severity.name}]: $tag: ${message.replace('\n', ' ').replace('\r', ' ')}"
}

/**
 * Writes the launcher log off the caller's thread, with account tokens, ids, player names, e-mail addresses and
 * the app's folders taken out of each line before it reaches the disk.
 */
@Singleton
class FileLauncherLog(
    private val files: LauncherLogFiles,
    private val redactor: suspend () -> LogRedactor,
    io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val mirrorToLogcat: Boolean = false,
    private val syncRedactor: () -> LogRedactor = { LogRedactor(emptyMap(), "", keepPlayerName = false) },
    private val logcat: (priority: Int, tag: String, message: String) -> Unit = { p, t, m -> Log.println(p, t, m) },
) : LauncherLogSink {
    @Inject constructor(
        @ApplicationContext context: Context,
        files: LauncherLogFiles,
        export: LogExport,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(files, CachedRedactor(export, context.packageName), io)

    private constructor(
        files: LauncherLogFiles,
        cached: CachedRedactor,
        io: CoroutineDispatcher,
    ) : this(
        files,
        cached::get,
        io,
        mirrorToLogcat = BuildConfig.DEBUG,
        syncRedactor = cached::currentOrBasic,
    )

    private class Entry(val at: Long, val severity: LogSeverity, val tag: String, val message: String)

    private val queue = Channel<Entry>(QUEUE_SIZE)
    private val scope = CoroutineScope(SupervisorJob() + io)

    init {
        scope.launch {
            for (e in queue) {
                runCatching {
                    files.append(redactor().redact(launcherLogLine(e.at, e.severity, e.tag, e.message)))
                }
            }
        }
    }

    override fun write(severity: LogSeverity, tag: String, message: String) {
        if (mirrorToLogcat) logcat(severity.priority(), tag, syncRedactor().redact(message))
        queue.trySend(Entry(clock(), severity, tag, message))
    }

    /** Flushes an uncaught exception directly to disk before the process exits. */
    fun writeCrash(thread: Thread, throwable: Throwable) {
        val now = clock()
        val stack = throwable.stackTraceToString()
        if (mirrorToLogcat) logcat(Log.ERROR, "crash", syncRedactor().redact("Uncaught exception on ${thread.name}\n$stack"))
        runCatching {
            val activeRedactor = syncRedactor()
            files.append(activeRedactor.redact(launcherLogLine(now, LogSeverity.ERROR, "crash", "Uncaught exception on ${thread.name}")))
            stack.lineSequence()
                .map { it.trimEnd() }
                .filter { it.isNotEmpty() }
                .take(MAX_CRASH_LINES)
                .forEach { line ->
                    files.append(activeRedactor.redact(launcherLogLine(now, LogSeverity.ERROR, "crash", line)))
                }
        }
    }

    private fun LogSeverity.priority() = when (this) {
        LogSeverity.DEBUG -> Log.DEBUG
        LogSeverity.INFO -> Log.INFO
        LogSeverity.WARN -> Log.WARN
        LogSeverity.ERROR -> Log.ERROR
    }

    private companion object {
        const val QUEUE_SIZE = 512
        const val MAX_CRASH_LINES = 64
    }
}

/** The accounts' secrets change rarely, so a redactor is rebuilt at most every half minute. */
internal class CachedRedactor(private val export: LogExport, private val packageName: String) {
    @Volatile private var built: LogRedactor? = null
    @Volatile private var builtAt = 0L

    suspend fun get(): LogRedactor {
        val now = System.currentTimeMillis()
        built?.takeIf { now - builtAt < TTL_MS }?.let { return it }
        return LogRedactor(export.secrets(), packageName, keepPlayerName = false).also { built = it; builtAt = now }
    }

    fun currentOrBasic(): LogRedactor = built ?: LogRedactor(emptyMap(), packageName, keepPlayerName = false)

    private companion object {
        const val TTL_MS = 30_000L
    }
}
