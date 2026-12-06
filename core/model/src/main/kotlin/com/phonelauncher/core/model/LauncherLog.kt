package com.phonelauncher.core.model

enum class LogSeverity { DEBUG, INFO, WARN, ERROR }

fun interface LauncherLogSink {
    fun write(severity: LogSeverity, tag: String, message: String)
}

/**
 * The launcher's own log: what it downloaded and installed, what phone-safe mode decided, what the crash doctor
 * found, and what failed. Does nothing until the app installs a [sink], so modules and tests can call it freely.
 * Messages must not carry secrets; the sink redacts what it knows (tokens, ids, player names) on top of that.
 */
object LauncherLog {
    @Volatile
    var sink: LauncherLogSink? = null

    fun d(tag: String, message: String) = write(LogSeverity.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = write(LogSeverity.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = write(LogSeverity.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = write(LogSeverity.ERROR, tag, message, error)

    private fun write(severity: LogSeverity, tag: String, message: String, error: Throwable?) {
        val s = sink ?: return
        val text = if (error == null) message else "$message: ${error.javaClass.simpleName}: ${error.message.orEmpty().lineSequence().firstOrNull().orEmpty()}"
        runCatching { s.write(severity, tag, text) }
    }
}
