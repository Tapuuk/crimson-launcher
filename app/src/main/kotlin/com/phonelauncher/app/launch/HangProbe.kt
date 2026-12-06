package com.phonelauncher.app.launch

import java.io.File

/** What the hang watch reads from disk on each poll. */
object HangProbe {
    class Read(val stamp: Long, val titleReached: Boolean, val visible: Boolean)

    private const val TITLE_LINE = "Sound engine started"
    private const val GAME_OUTPUT = "latestlog.txt"
    private const val EVENTS = "events.jsonl"

    /**
     * [stamp] changes when either log gets longer. [titleReached] is looked for only when [checkTitle]: the game logs
     * that line as its title screen shows. [visible] is false when the last foreground or background event the game
     * recorded was a background one.
     */
    fun read(gameLog: File, sessionDir: File, checkTitle: Boolean): Read {
        val output = File(sessionDir, GAME_OUTPUT)
        val stamp = gameLog.length() * 31 + output.length()
        val title = checkTitle && gameLog.isFile && runCatching { gameLog.useLines { l -> l.any { TITLE_LINE in it } } }.getOrDefault(false)
        val events = File(sessionDir, EVENTS)
        val last = if (events.isFile) runCatching {
            events.useLines { l -> l.lastOrNull { "app_background" in it || "app_foreground" in it } }
        }.getOrNull() else null
        return Read(stamp, title, last == null || "app_background" !in last)
    }
}
