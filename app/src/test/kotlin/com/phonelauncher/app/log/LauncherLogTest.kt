package com.phonelauncher.app.log

import com.phonelauncher.app.ui.logs.LogLevel
import com.phonelauncher.app.ui.logs.LogLevels
import com.phonelauncher.app.ui.logs.LogRedactor
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.LauncherLogSink
import com.phonelauncher.core.model.LogSeverity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LauncherLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun resetSink() {
        LauncherLog.sink = null
    }

    @Test fun rotationKeepsTwoFilesWithinTheLimitAndDropsTheOldest() {
        val files = LauncherLogFiles(tmp.newFolder(), maxBytes = 1_000)
        repeat(100) { files.append("line %03d ".format(it) + "x".repeat(40)) }
        assertTrue(files.current.length() <= 1_000)
        assertTrue(files.previous.length() <= 1_000)
        val lines = files.lines()
        assertEquals("line 099 " + "x".repeat(40), lines.last())
        assertTrue("the oldest lines are gone", "line 000 ${"x".repeat(40)}" !in lines)
        assertEquals("what is left runs in order, with no gap", lines.map { it.substring(5, 8).toInt() }, (lines.first().substring(5, 8).toInt()..99).toList())
        assertEquals(setOf("launcher.log", "launcher.1.log"), files.current.parentFile!!.list()!!.toSet())
    }

    @Test fun aSingleHugeLineIsCutSoItCannotBreakTheLimit() {
        val files = LauncherLogFiles(tmp.newFolder(), maxBytes = 10_000)
        files.append("y".repeat(1_000_000))
        assertEquals(LauncherLogFiles.MAX_LINE_CHARS, files.lines().single().length)
    }

    @Test fun theVersionChangesWithEveryLineAndClearEmptiesTheLog() {
        val files = LauncherLogFiles(tmp.newFolder())
        val empty = files.version()
        files.append("one")
        val one = files.version()
        files.append("two")
        assertTrue(empty != one && one != files.version())
        files.clear()
        assertEquals(emptyList<String>(), files.lines())
    }

    @Test fun aLineReadsAsALauncherLevelInTheLogViewer() {
        val warn = launcherLogLine(0L, LogSeverity.WARN, "install", "Mod failed\nsecond line")
        assertTrue(warn, Regex("""^\[\d{4}-\d\d-\d\d \d\d:\d\d:\d\d] \[Launcher/WARN]: install: Mod failed second line$""").matches(warn))
        assertEquals(LogLevel.WARN, LogLevels.lines(listOf(warn)).single().level)
        assertEquals(LogLevel.ERROR, LogLevels.lines(listOf(launcherLogLine(0L, LogSeverity.ERROR, "t", "m"))).single().level)
    }

    @Test fun tokensAccountNamesAndEmailsNeverReachTheFile() = runTest {
        val token = "eyJhbGciOiJIUzI1NiJ9.eyJ4dWlkIjoiMjUzNTQxMjM0NTY3ODkwMSJ9.c2lnbmF0dXJlX3BhcnQ"
        val redactor = LogRedactor(mapOf("M1cr0s0ftTokenValue" to "<access token>", "Steve_99" to LogRedactor.PLAYER), "com.phonelauncher", keepPlayerName = false)
        val files = LauncherLogFiles(tmp.newFolder())
        val log = FileLauncherLog(files, { redactor }, StandardTestDispatcher(testScheduler), clock = { 0L })
        LauncherLog.sink = LauncherLogSink(log::write)

        LauncherLog.i("launch", "Starting as Steve_99 with M1cr0s0ftTokenValue")
        LauncherLog.w("auth", "Refresh failed for steve@example.com with $token --accessToken abc123def")
        LauncherLog.e("install", "Could not write /data/user/0/com.phonelauncher/files/x", IllegalStateException("bad zip"))
        advanceUntilIdle()

        val text = files.lines().joinToString("\n")
        for (secret in listOf("Steve_99", "M1cr0s0ftTokenValue", "steve@example.com", token, "abc123def", "/data/user/0")) {
            assertFalse("$secret is still in the log", secret in text)
        }
        assertTrue(text, "<player>" in text && "<access token>" in text && "<email>" in text && "<app data>" in text)
        assertTrue(text, "IllegalStateException: bad zip" in text)
        assertEquals(3, files.lines().size)
    }

    @Test fun writeCrashWritesSynchronouslyAndRedactsSecrets() {
        val files = LauncherLogFiles(tmp.newFolder())
        val token = "eyJhbGciOiJIUzI1NiJ9.eyJ4dWlkIjoiMjUzNTQxMjM0NTY3ODkwMSJ9.c2lnbmF0dXJlX3BhcnQ"
        val redactor = LogRedactor(mapOf("SecretTok" to "<access token>", "Alex_1" to LogRedactor.PLAYER), "com.phonelauncher", keepPlayerName = false)
        val log = FileLauncherLog(
            files,
            { error("suspend redactor should not run on crash") },
            StandardTestDispatcher(),
            clock = { 0L },
            syncRedactor = { redactor },
        )

        val boom = IllegalArgumentException("Padding must be non-negative for Alex_1 with SecretTok $token")
        log.writeCrash(Thread.currentThread(), boom)

        val text = files.lines().joinToString("\n")
        assertTrue("crash header missing:\n$text", "[Launcher/ERROR]: crash: Uncaught exception on " in text)
        assertTrue("exception message missing:\n$text", "IllegalArgumentException: Padding must be non-negative" in text)
        assertFalse("token leaked:\n$text", token in text)
        assertFalse("secret leaked:\n$text", "SecretTok" in text)
        assertFalse("player leaked:\n$text", "Alex_1" in text)
        assertTrue("redaction markers missing:\n$text", "<player>" in text && "<access token>" in text)
        assertEquals(LogLevel.ERROR, LogLevels.lines(files.lines()).first().level)
    }

    @Test fun logcatOnlyGetsRedactedLines() {
        val redactor = LogRedactor(mapOf("SecretTok" to "<access token>", "Alex_1" to LogRedactor.PLAYER), "com.phonelauncher", keepPlayerName = false)
        val mirrored = mutableListOf<String>()
        val log = FileLauncherLog(
            LauncherLogFiles(tmp.newFolder()),
            { redactor },
            StandardTestDispatcher(),
            mirrorToLogcat = true,
            syncRedactor = { redactor },
            logcat = { _, _, m -> mirrored += m },
        )

        log.write(LogSeverity.INFO, "launch", "Starting as Alex_1 with SecretTok")
        log.writeCrash(Thread.currentThread(), IllegalStateException("bad token SecretTok for Alex_1"))

        val text = mirrored.joinToString("\n")
        assertEquals(2, mirrored.size)
        assertFalse(text, "SecretTok" in text || "Alex_1" in text)
        assertTrue(text, "<player>" in text && "<access token>" in text && "IllegalStateException" in text)
    }

    @Test fun nothingReachesLogcatUnlessAsked() {
        val mirrored = mutableListOf<String>()
        val log = FileLauncherLog(LauncherLogFiles(tmp.newFolder()), { error("unused") }, StandardTestDispatcher(), logcat = { _, _, m -> mirrored += m })
        log.write(LogSeverity.INFO, "launch", "hello")
        log.writeCrash(Thread.currentThread(), RuntimeException("x"))
        assertTrue(mirrored.isEmpty())
    }

    @Test fun loggingWithoutASinkDoesNothing() {
        LauncherLog.sink = null
        LauncherLog.e("x", "nothing listens", RuntimeException("no"))
    }
}
