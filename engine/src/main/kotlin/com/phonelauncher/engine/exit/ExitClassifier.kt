package com.phonelauncher.engine.exit

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.KillCause

/** What the `:game` process wrote to `<channel>/exit` (first writer wins; see plhook.c). */
data class ExitRecord(val exitCode: Int?, val signal: Int?)

/** How the launcher learned the game process ended, when no exit file says. */
enum class DeathHint { NONE, LOW_MEMORY, USER_REQUESTED, SIGNALED, NATIVE_CRASH, OTHER }

object ExitClassifier {
    fun parse(text: String): ExitRecord? {
        var code: Int? = null
        var signal: Int? = null
        for (line in text.lineSequence()) {
            val (k, v) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: continue
            when (k.trim()) {
                "exitCode" -> code = v.trim().toIntOrNull()
                "signal" -> signal = v.trim().toIntOrNull()
            }
        }
        return if (code == null && signal == null) null else ExitRecord(code, signal)
    }

    /**
     * Precedence: a launch failure, then the first-frame watchdog, then what the game process wrote,
     * then a JVM fatal error log or the game's own native crash report, then a stop the user asked for, then what
     * Android reports about the dead process. [noFirstFrame] is the watchdog's reason when it stopped the game.
     * [nativeCrashReport] is the text of `native-crash.txt` written by the game's crash handler during this launch.
     */
    fun classify(
        record: ExitRecord?,
        launchFailure: String?,
        noFirstFrame: String?,
        stopRequested: Boolean,
        hint: DeathHint,
        hintSignal: Int?,
        nowEpochMs: Long,
        jvmFatalError: Boolean = false,
        nativeCrashReport: String? = null,
    ): ExitInfo {
        if (launchFailure != null) {
            return ExitInfo(record?.exitCode, record?.signal, ExitReason.LAUNCH_FAILED, nowEpochMs, launchFailure)
        }
        if (noFirstFrame != null) {
            return ExitInfo(record?.exitCode, record?.signal, ExitReason.NO_FIRST_FRAME, nowEpochMs, noFirstFrame)
        }
        if (record != null) {
            record.signal?.let { sig ->
                val reason = if (sig == SIGKILL) ExitReason.KILLED_BY_SYSTEM else ExitReason.NATIVE_CRASH
                return ExitInfo(record.exitCode, sig, reason, nowEpochMs, signalName(sig))
            }
            val code = record.exitCode ?: 0
            if (jvmFatalError && code != 0) return ExitInfo(code, null, ExitReason.NATIVE_CRASH, nowEpochMs, "The JVM hit a fatal error (hs_err log)")
            return if (code == 0) ExitInfo(0, null, ExitReason.NORMAL, nowEpochMs)
            else ExitInfo(code, null, ExitReason.JAVA_CRASH, nowEpochMs, "Java exited with code $code")
        }
        if (jvmFatalError) return ExitInfo(null, hintSignal, ExitReason.NATIVE_CRASH, nowEpochMs, "The JVM hit a fatal error (hs_err log)")
        if (nativeCrashReport != null) {
            val sig = REPORT_SIGNAL.find(nativeCrashReport)?.groupValues?.get(1)?.toIntOrNull() ?: hintSignal
            return ExitInfo(null, sig, ExitReason.NATIVE_CRASH, nowEpochMs, sig?.let(::signalName) ?: "The game's crash handler ran")
        }
        if (stopRequested) return ExitInfo(null, hintSignal, ExitReason.USER_STOPPED, nowEpochMs)
        return when (hint) {
            DeathHint.NATIVE_CRASH -> ExitInfo(null, hintSignal, ExitReason.NATIVE_CRASH, nowEpochMs, hintSignal?.let(::signalName))
            DeathHint.SIGNALED -> if (hintSignal != null && hintSignal != SIGKILL) {
                ExitInfo(null, hintSignal, ExitReason.NATIVE_CRASH, nowEpochMs, signalName(hintSignal))
            } else {
                ExitInfo(null, hintSignal, ExitReason.KILLED_BY_SYSTEM, nowEpochMs, "The game process was killed")
            }
            DeathHint.LOW_MEMORY -> ExitInfo(null, hintSignal, ExitReason.KILLED_BY_SYSTEM, nowEpochMs, "Android stopped the game to free memory", killCause = KillCause.LOW_MEMORY)
            DeathHint.USER_REQUESTED -> ExitInfo(null, hintSignal, ExitReason.KILLED_BY_SYSTEM, nowEpochMs, "The app was force-stopped", killCause = KillCause.USER)
            DeathHint.OTHER -> ExitInfo(null, hintSignal, ExitReason.KILLED_BY_SYSTEM, nowEpochMs, "The game process ended without reporting an exit")
            DeathHint.NONE -> ExitInfo(null, hintSignal, ExitReason.KILLED_BY_SYSTEM, nowEpochMs, "The game process ended without reporting an exit", noReason = true)
        }
    }

    fun signalName(sig: Int): String = when (sig) {
        4 -> "SIGILL"; 5 -> "SIGTRAP"; 6 -> "SIGABRT"; 7 -> "SIGBUS"; 8 -> "SIGFPE"
        9 -> "SIGKILL"; 11 -> "SIGSEGV"; 13 -> "SIGPIPE"; 15 -> "SIGTERM"
        else -> "signal $sig"
    }

    const val SIGKILL = 9
    private val REPORT_SIGNAL = Regex("""^signal (\d+)""")
    /** The first-frame watchdog gives up after this long with no new log output... */
    const val FIRST_FRAME_IDLE_MS = 60_000L
    /** ...or after this long in total. */
    const val FIRST_FRAME_MAX_MS = 5 * 60_000L
}
