package com.phonelauncher.app.ui.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.GZIPOutputStream

class LogTextTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun level(line: String, previous: LogLevel = LogLevel.UNKNOWN) = LogLevels.detect(line, previous)

    @Test fun levelsFromEachLogFormat() {
        assertEquals(LogLevel.INFO, level("[12:34:56] [Render thread/INFO]: Backend library: LWJGL version 3.3.3"))
        assertEquals(LogLevel.WARN, level("[12:34:56] [main/WARN] (FabricLoader/Mixin) Reference map 'x.refmap.json' could not be read"))
        assertEquals(LogLevel.ERROR, level("[18Nov2026 12:34:56.789] [main/ERROR] [net.minecraftforge.fml.loading/]: Missing mods"))
        assertEquals(LogLevel.FATAL, level("[12:34:56] [Server thread/FATAL]: Encountered an unexpected exception"))
        assertEquals(LogLevel.DEBUG, level("[12:34:56] [main/DEBUG]: Loading"))
        assertEquals(LogLevel.INFO, level("2013-07-01 12:00:00 [INFO] Setting user: Steve"))
        assertEquals(LogLevel.ERROR, level("SEVERE: Unable to launch"))
        assertEquals(LogLevel.WARN, level("WARNING: An illegal reflective access operation has occurred"))
    }

    @Test fun levelInMessageTextDoesNotCount() {
        assertEquals(LogLevel.INFO, level("[12:34:56] [main/INFO]: chat says [ERROR] hello"))
        assertEquals(LogLevel.UNKNOWN, level("Picked up JAVA_TOOL_OPTIONS: [ERROR]"))
    }

    @Test fun stackTracesKeepTheLevelOfTheirLine() {
        val lines = LogLevels.lines(
            listOf(
                "[12:34:56] [Render thread/ERROR]: Failed to load shader",
                "java.lang.IllegalStateException: bad",
                "\tat net.minecraft.client.Foo.bar(Foo.java:12)",
                "Caused by: java.io.IOException: gone",
                "\t... 3 more",
                "",
                "[12:34:57] [Render thread/INFO]: Reloading",
                "\t- fabric-api 0.100.0",
            ),
        ).map { it.level }
        assertEquals(
            listOf(LogLevel.ERROR, LogLevel.ERROR, LogLevel.ERROR, LogLevel.ERROR, LogLevel.ERROR, LogLevel.ERROR, LogLevel.INFO, LogLevel.INFO),
            lines,
        )
    }

    @Test fun anExceptionWithoutALevelIsAnError() {
        assertEquals(LogLevel.ERROR, level("Exception in thread \"main\" java.lang.NoClassDefFoundError: x", LogLevel.INFO))
        assertEquals(LogLevel.ERROR, level("java.lang.OutOfMemoryError: Java heap space", LogLevel.INFO))
        assertEquals(LogLevel.FATAL, level("java.lang.RuntimeException: boom", LogLevel.FATAL))
        assertEquals(LogLevel.UNKNOWN, level("Hello from the launcher", LogLevel.ERROR))
    }

    @Test fun searchIsCaseInsensitiveAndFindsEveryHit() {
        val lines = LogLevels.lines(listOf("Sodium sodium", "nothing", "SODIUM loaded"))
        assertEquals(
            listOf(LogMatch(0, 0, 6), LogMatch(0, 7, 13), LogMatch(2, 0, 6)),
            LogSearch.find(lines, "sodium"),
        )
        assertTrue(LogSearch.find(lines, "").isEmpty())
        assertTrue(LogSearch.find(lines, "iris").isEmpty())
        assertEquals(2, LogSearch.find(LogLevels.lines(listOf("aaaa")), "aa").size)
    }

    @Test fun tailReturnsOnlyWholeNewLines() {
        val f = tmp.newFile("latestlog.txt")
        val tail = LogTail(f)
        assertTrue(tail.read().lines.isEmpty())
        f.appendText("first\r\nsec")
        assertEquals(listOf("first"), tail.read().lines)
        f.appendText("ond\nthird\n")
        assertEquals(listOf("second", "third"), tail.read().lines)
        assertTrue(tail.read().lines.isEmpty())
    }

    @Test fun tailKeepsACharacterSplitAcrossWrites() {
        val f = tmp.newFile("latestlog.txt")
        val tail = LogTail(f)
        val bytes = "Привет мир\n".toByteArray()
        f.appendBytes(bytes.copyOfRange(0, 3))
        assertTrue(tail.read().lines.isEmpty())
        f.appendBytes(bytes.copyOfRange(3, bytes.size))
        assertEquals(listOf("Привет мир"), tail.read().lines)
    }

    @Test fun tailStartsOverWhenTheFileIsReplaced() {
        val f = tmp.newFile("latestlog.txt")
        val tail = LogTail(f)
        f.writeText("a long first version of the log\n")
        tail.read()
        f.writeText("plain\n")
        val b = tail.read()
        assertTrue(b.reset)
        assertEquals(listOf("plain"), b.lines)
    }

    @Test fun tailTurnsLog4jEventsIntoPlainLines() {
        val f = tmp.newFile("latestlog.txt")
        val tail = LogTail(f)
        f.appendText("Picked up options\n<log4j:Event logger=\"x\" timestamp=\"0\" level=\"WARN\" thread=\"Render thread\">\n")
        assertEquals(listOf("Picked up options"), tail.read().lines)
        f.appendText("  <log4j:Message><![CDATA[Low memory]]></log4j:Message>\n</log4j:Event>\nafter\n")
        val lines = tail.read().lines
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].endsWith("[Render thread/WARN]: Low memory"))
        assertEquals("after", lines[1])
        assertEquals(LogLevel.WARN, LogLevels.detect(lines[0], LogLevel.UNKNOWN))
    }

    @Test fun bufferKeepsTheNewestLines() {
        val b = LogBuffer(maxLines = 3)
        b.add(listOf("1", "2", "3", "4", "5"))
        assertEquals(listOf("3", "4", "5"), b.snapshot().map { it.text })
    }

    @Test fun readsGzippedLogs() {
        val dir = tmp.newFolder("game", "logs")
        val gz = File(dir, "2026-11-18-1.log.gz")
        GZIPOutputStream(gz.outputStream()).bufferedWriter().use {
            it.write("[10:00:00] [main/INFO]: Loading Minecraft 1.21.4\n[10:00:01] [main/ERROR]: Broken\n")
        }
        val lines = runBlocking { LogFiles.read(gz) }
        assertEquals(listOf("[10:00:00] [main/INFO]: Loading Minecraft 1.21.4", "[10:00:01] [main/ERROR]: Broken"), lines.map { it.text })
        assertEquals(listOf(LogLevel.INFO, LogLevel.ERROR), lines.map { it.level })
    }

    @Test fun aHugeLineIsCutInBothReaders() {
        val huge = "x".repeat(200_000)
        val f = tmp.newFile("latestlog.txt")
        val tail = LogTail(f)
        f.writeText("$huge\nnext\n")
        val lines = tail.read().lines
        assertEquals(listOf(MAX_LINE_CHARS + 1, 4), lines.map { it.length })
        assertTrue(lines[0].endsWith("…"))

        val gz = File(tmp.root, "big.log.gz")
        GZIPOutputStream(gz.outputStream()).bufferedWriter().use { it.write("$huge\r\nnext\n") }
        assertEquals(listOf(MAX_LINE_CHARS + 1, 4), runBlocking { LogFiles.read(gz) }.map { it.text.length })
    }

    @Test fun readingStopsAtTheByteCap() {
        val gz = File(tmp.root, "bomb.log.gz")
        val lineBytes = 1025
        GZIPOutputStream(gz.outputStream()).bufferedWriter().use { w ->
            repeat(70_000) { w.write("%07d ".format(it) + "y".repeat(lineBytes - 9) + "\n") }
        }
        val last = runBlocking { LogFiles.read(gz, maxLines = 1) }.single().text
        val endsIn = (LogFiles.MAX_READ_BYTES / lineBytes).toInt()
        assertEquals("%07d".format(endsIn), last.take(7))
        assertEquals((LogFiles.MAX_READ_BYTES % lineBytes).toInt(), last.length)
    }

    @Test fun aBrokenGzipFailsWithAnIoError() {
        val gz = File(tmp.root, "broken.log.gz").apply { writeText("not gzip") }
        assertTrue(runCatching { runBlocking { LogFiles.read(gz) } }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun listsLogsAndCrashReportsNewestFirst() {
        val game = tmp.newFolder("game")
        File(game, "logs").mkdirs()
        File(game, "crash-reports").mkdirs()
        File(game, "logs/old.log.gz").apply { writeText("x"); setLastModified(1_000_000) }
        File(game, "crash-reports/crash-2026.txt").apply { writeText("yy"); setLastModified(3_000_000) }
        File(game, "logs/latest.log").apply { writeText("zzz"); setLastModified(2_000_000) }
        File(game, "options.txt").writeText("not a log")
        val list = LogFiles.list(game)
        assertEquals(listOf("crash-reports/crash-2026.txt", "logs/latest.log", "logs/old.log.gz"), list.map { it.path })
        assertEquals(2L, list[0].bytes)
    }

    @Test fun resolveOnlyAllowsTheLogFolders() {
        val game = tmp.newFolder("game")
        File(game, "logs").mkdirs()
        File(game, "logs/latest.log").writeText("x")
        assertEquals(File(game, "logs/latest.log").canonicalFile, LogFiles.resolve(game, "logs/latest.log"))
        assertNull(LogFiles.resolve(game, "options.txt"))
        assertNull(LogFiles.resolve(game, "logs/../options.txt"))
        assertNull(LogFiles.resolve(game, "../other/logs/latest.log"))
    }

    @Test fun shareNamesArePlainFileNames() {
        assertEquals("2026-11-18-1.log", LogFiles.shareName("2026-11-18-1.log.gz"))
        assertEquals("My_Pack-latest.log", LogFiles.shareName("My Pack-latest.log"))
        assertEquals("crash.txt", LogFiles.shareName("crash.txt"))
    }
}
