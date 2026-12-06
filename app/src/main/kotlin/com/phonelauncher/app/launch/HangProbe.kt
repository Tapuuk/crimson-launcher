package com.phonelauncher.app.launch

import java.io.File

/** What the hang watch reads from disk on each poll. */
object HangProbe {
    class Read(val stamp: Long, val titleReached: Boolean, val visible: Boolean)

    private const val TITLE_LINE = "Sound engine started"
    private const val GAME_OUTPUT = "latestlog.txt"
    private const val EVENTS = "events.jsonl"

    /** Incrementally tails [gameLog] and `<sessionDir>/events.jsonl` across polls without re-reading unchanged bytes. */
    class Watcher(
        private val gameLog: File,
        sessionDir: File,
        chunkSize: Int = IncrementalLogReader.DEFAULT_CHUNK_SIZE,
    ) {
        private val output = File(sessionDir, GAME_OUTPUT)
        private val gameLogReader = IncrementalLogReader(gameLog, chunkSize)
        private val eventsReader = IncrementalLogReader(File(sessionDir, EVENTS), chunkSize)
        private var titleReached = false
        private var visible = true

        internal val gameLogBytesRead: Long get() = gameLogReader.totalBytesRead
        internal val eventsBytesRead: Long get() = eventsReader.totalBytesRead

        fun read(checkTitle: Boolean): Read {
            val stamp = gameLog.length() * 31 + output.length()
            if (checkTitle && !titleReached) {
                runCatching {
                    gameLogReader.read(
                        onReset = { titleReached = false },
                        onPartialLine = { if (TITLE_LINE in it) titleReached = true },
                    ) { line ->
                        if (TITLE_LINE in line) titleReached = true
                    }
                }
            }
            runCatching {
                eventsReader.read(
                    onReset = { visible = true },
                    onPartialLine = { updateVisible(it) },
                ) { line ->
                    updateVisible(line)
                }
            }
            return Read(stamp, checkTitle && titleReached, visible)
        }

        private fun updateVisible(line: String) {
            if ("app_background" in line || "app_foreground" in line) {
                visible = "app_background" !in line
            }
        }
    }

    /**
     * [stamp] changes when either log gets longer. [titleReached] is looked for only when [checkTitle]: the game logs
     * that line as its title screen shows. [visible] is false when the last foreground or background event the game
     * recorded was a background one.
     */
    fun read(gameLog: File, sessionDir: File, checkTitle: Boolean): Read =
        Watcher(gameLog, sessionDir).read(checkTitle)
}
