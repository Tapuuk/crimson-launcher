package com.phonelauncher.app

import com.phonelauncher.app.launch.HangProbe
import com.phonelauncher.app.launch.IncrementalLogReader
import com.phonelauncher.app.launch.LaunchController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IncrementalLogWatchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun largeGrowingLogsDoNotRereadEarlierBytes() {
        val gameLog = tmp.newFile("latest.log")
        val sessionDir = tmp.newFolder("session")
        val events = File(sessionDir, "events.jsonl")

        val filler = "[21:00:00] [Render thread/INFO]: ".padEnd(180, 'x') + "\n"
        gameLog.writeText(filler.repeat(12_000)) // ~2.16 MB
        events.writeText("{\"type\":\"note\",\"msg\":\"ok\"}\n".repeat(4_000))

        val watcher = HangProbe.Watcher(gameLog, sessionDir)
        val initialGameSize = gameLog.length()
        val initialEventsSize = events.length()

        val first = watcher.read(checkTitle = true)
        assertFalse(first.titleReached)
        assertTrue(first.visible)
        assertEquals(initialGameSize, watcher.gameLogBytesRead)
        assertEquals(initialEventsSize, watcher.eventsBytesRead)

        // Idle polls read zero additional bytes.
        val second = watcher.read(checkTitle = true)
        assertFalse(second.titleReached)
        assertEquals(initialGameSize, watcher.gameLogBytesRead)
        assertEquals(initialEventsSize, watcher.eventsBytesRead)

        // Appending reads only the newly appended bytes.
        val titleLine = "[21:01:00] [Render thread/INFO]: Sound engine started\n"
        val bgEvent = "{\"type\":\"app_background\"}\n"
        gameLog.appendText(titleLine)
        events.appendText(bgEvent)

        val third = watcher.read(checkTitle = true)
        assertTrue(third.titleReached)
        assertFalse(third.visible)
        assertEquals(initialGameSize + titleLine.toByteArray().size, watcher.gameLogBytesRead)
        assertEquals(initialEventsSize + bgEvent.toByteArray().size, watcher.eventsBytesRead)

        // After titleReached is latched false by LaunchController, checkTitle=false reads zero gameLog bytes.
        val extraGame = "[21:02:00] [Render thread/INFO]: loading world\n"
        gameLog.appendText(extraGame)
        val fgEvent = "{\"type\":\"app_foreground\"}\n"
        events.appendText(fgEvent)

        val fourth = watcher.read(checkTitle = false)
        assertFalse(fourth.titleReached)
        assertTrue(fourth.visible)
        assertEquals(initialGameSize + titleLine.toByteArray().size, watcher.gameLogBytesRead)
        assertEquals(initialEventsSize + bgEvent.toByteArray().size + fgEvent.toByteArray().size, watcher.eventsBytesRead)
    }

    @Test
    fun splitLinesAndMultiByteUtf8AcrossChunksAndPollsMatchCleanly() {
        val gameLog = tmp.newFile("split.log")
        val sessionDir = tmp.newFolder("session-split")
        val events = File(sessionDir, "events.jsonl")

        // Small 11-byte chunk size forces lines and multi-byte UTF-8 glyphs to split across chunk boundaries.
        val watcher = HangProbe.Watcher(gameLog, sessionDir, chunkSize = 11)
        val watch = LaunchController.CrashReportWatch(gameLog, since = 0L, chunkSize = 11)

        // Partial line with multi-byte UTF-8 (4-byte emoji + 2-byte accented char) split across polls.
        gameLog.writeBytes("[INFO] café 🔥 Sound ".toByteArray(Charsets.UTF_8))
        events.writeText("{\"type\":\"app_")
        assertFalse(watcher.read(checkTitle = true).titleReached)
        assertTrue(watcher.read(checkTitle = true).visible)
        assertFalse(watch.found())

        // Complete the title line and start a partial crash-report line.
        gameLog.appendBytes("engine started\r\nCrash report ".toByteArray(Charsets.UTF_8))
        events.appendText("background\"}\n{\"type\":\"app_")
        val r1 = watcher.read(checkTitle = true)
        assertTrue(r1.titleReached)
        assertFalse(r1.visible)
        assertFalse(watch.found())

        // Complete both pending lines on the next poll.
        gameLog.appendText("saved to /g/crash.txt\n")
        events.appendText("foreground\"}\n")
        val r2 = watcher.read(checkTitle = false)
        assertTrue(r2.visible)
        assertTrue(watch.found())
    }

    @Test
    fun truncationAndRotationResetOffsetsAndState() {
        val gameLog = tmp.newFile("rotated.log")
        val sessionDir = tmp.newFolder("session-rot")
        val events = File(sessionDir, "events.jsonl")

        val watcher = HangProbe.Watcher(gameLog, sessionDir, chunkSize = 16)
        gameLog.writeText("filler line ".repeat(50) + "\n")
        events.writeText("{\"type\":\"note\"}\n".repeat(10) + "{\"type\":\"app_background\"}\n")

        val r1 = watcher.read(checkTitle = true)
        assertFalse(r1.titleReached)
        assertFalse(r1.visible)

        // Truncate/rotate both files to shorter contents.
        gameLog.writeText("Sound engine started\n")
        events.writeText("{\"type\":\"note\",\"padding\":\"0123456789abcdef\"}\n")

        val r2 = watcher.read(checkTitle = true)
        assertTrue(r2.titleReached)
        assertTrue(r2.visible)

        // Truncate events again to a shorter file without trailing newline.
        events.writeText("{\"type\":\"app_background\"}")
        assertFalse(watcher.read(checkTitle = false).visible)
    }

    @Test
    fun crashReportWatchIgnoresOldLogAndHandlesLargeGrowthAndTruncation() {
        val log = tmp.newFile("latest-crash.log")
        log.writeText("Crash report saved to /old/crash.txt\n")
        log.setLastModified(1_000L)

        val watch = LaunchController.CrashReportWatch(log, since = 10_000L, chunkSize = 32)
        assertFalse(watch.found())
        assertEquals(0L, watch.bytesRead)

        // Rewrite with a large current-launch log that has no crash report yet.
        val filler = "[21:00:00] [main/INFO]: loading mod ".padEnd(100, 'a') + "\n"
        log.writeText(filler.repeat(500))
        log.setLastModified(12_000L)
        assertFalse(watch.found())
        val firstBytes = watch.bytesRead
        assertEquals(log.length(), firstBytes)

        // Re-polling without changes reads zero bytes.
        assertFalse(watch.found())
        assertEquals(firstBytes, watch.bytesRead)

        // Appending crash line detects it without re-reading earlier bytes.
        val crashLine = "[21:00:05] [main/FATAL]: Crash report saved to /g/crash-2026.txt\n"
        log.appendText(crashLine)
        assertTrue(watch.found())
        assertEquals(firstBytes + crashLine.toByteArray().size, watch.bytesRead)

        // Truncating the log clears matched state and reads from offset 0 again.
        log.writeText("[21:00:06] [main/INFO]: fresh log\n")
        assertFalse(watch.found())
        log.appendText(crashLine)
        assertTrue(watch.found())
    }

    @Test
    fun incrementalReaderPreservesExactLineSequenceAcrossChunkSizes() {
        val file = tmp.newFile("seq.log")
        val reader = IncrementalLogReader(file, chunkSize = 7)
        val lines = mutableListOf<String>()

        file.writeText("alpha\r\nbeta\ngamma")
        reader.read { lines += it }
        assertEquals(listOf("alpha", "beta"), lines)

        file.appendText("delta\nepsilon\n")
        reader.read { lines += it }
        assertEquals(listOf("alpha", "beta", "gammadelta", "epsilon"), lines)
    }
}
