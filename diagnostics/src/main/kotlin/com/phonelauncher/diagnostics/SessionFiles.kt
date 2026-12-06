package com.phonelauncher.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SessionFiles {
    const val SESSION_JSON = "session.json"
    const val FRAMES_BIN = "frames.bin"
    const val PERF_CSV = "perf.csv"
    const val GC_LOG = "gc.log"
    const val EVENTS_JSONL = "events.jsonl"
    const val LATEST_LOG = "latest.log"

    /** The game's raw stdout and stderr, written by the engine. */
    const val GAME_OUTPUT = "latestlog.txt"
    const val CRASH_REPORTS = "crash-reports"
    const val LOGCAT_TXT = "logcat.txt"
    const val NATIVE_CRASH_TXT = "native-crash.txt"
    const val STATS_CACHE_JSON = "stats.json"

    /** Present while a recorder is writing the folder; holds the recording process's pid. */
    const val RECORDING_MARKER = "recording"

    /** Port and token of the agent listener, left for the `:game` process when it takes the recording over. */
    const val AGENT_HANDOFF = ".agent"

    /** A session folder being set up; readers skip names starting with a dot. */
    const val STAGING_PREFIX = "."

    fun isSessionDir(f: File): Boolean = f.isDirectory && !f.name.startsWith(STAGING_PREFIX)

    const val AGENT_ASSET = "diagnostics/stats-agent.jar"

    private const val FOLDER_PATTERN = "yyyyMMdd-HHmmss"

    fun folderName(wallEpochMs: Long): String =
        SimpleDateFormat(FOLDER_PATTERN, Locale.ROOT).format(Date(wallEpochMs))

    /** A new folder under [instanceSessionsDir] named after the start time, suffixed when that second is taken. */
    fun newSessionDir(instanceSessionsDir: File, wallEpochMs: Long): File {
        val base = folderName(wallEpochMs)
        var candidate = File(instanceSessionsDir, base)
        var n = 2
        while (candidate.exists()) {
            candidate = File(instanceSessionsDir, "$base-$n")
            n++
        }
        return candidate
    }
}
