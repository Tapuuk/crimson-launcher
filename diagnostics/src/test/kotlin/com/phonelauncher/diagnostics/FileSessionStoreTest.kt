package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.core.model.ShareRedaction
import com.phonelauncher.engine.exit.SessionScrubber
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

@OptIn(ExperimentalCoroutinesApi::class)
class FileSessionStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val otherProcessPid = 31337

    private fun writeSession(
        paths: FakePaths,
        instanceId: String,
        startedAt: Long,
        frameCount: Int = 100,
        padBytes: Int = 0,
        ended: Boolean = true,
        markerPid: Int? = null,
        recordGameTime: Boolean = true,
    ): File {
        val dir = File(paths.sessionsDir(instanceId), SessionFiles.folderName(startedAt)).apply { mkdirs() }
        val record = SessionRecord(
            instanceId = instanceId,
            start = sessionStart(instanceId).copy(recordGameTime = recordGameTime),
            startedAtEpochMs = startedAt,
            startedAtMonoNanos = 5_000_000_000L,
            endedAtEpochMs = if (ended) startedAt + 60_000 else null,
            exit = if (ended) ExitInfo(0, null, ExitReason.NORMAL, startedAt + 60_000) else null,
        )
        DiagnosticsJson.writeRecord(dir, record)
        val frames = syntheticFrames(frameCount, 16_000_000L)
        FramesWriter(File(dir, SessionFiles.FRAMES_BIN)).use { it.append(frames, frames.size) }
        if (padBytes > 0) File(dir, "latest.log").writeBytes(ByteArray(padBytes))
        if (markerPid != null) File(dir, SessionFiles.RECORDING_MARKER).writeText(markerPid.toString())
        return dir
    }

    private fun dirSize(dir: File) = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Test
    fun aSessionKeepsTheRecordGameTimeChoiceItStartedWith() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        writeSession(paths, "a", 1_700_000_000_000L, recordGameTime = false)
        writeSession(paths, "a", 1_700_000_100_000L)
        val fromBeforeTheSwitch = File(writeSession(paths, "a", 1_700_000_200_000L), SessionFiles.SESSION_JSON)
        val json = fromBeforeTheSwitch.readText()
        fromBeforeTheSwitch.writeText(json.replace(Regex(",\\s*\"recordGameTime\": true"), ""))
        assertFalse("recordGameTime" in fromBeforeTheSwitch.readText())

        assertEquals(listOf(true, true, false), store.sessions("a").first().map { it.recordGameTime })
    }

    @Test
    fun retentionKeepsNewestCount() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val hour = 3_600_000L
        val dirs = (0 until 5).map { writeSession(paths, if (it % 2 == 0) "a" else "b", 1_700_000_000_000L + it * hour) }

        val deleted = store.applyRetention(maxSessions = 3, maxBytes = Long.MAX_VALUE)

        assertEquals(dirs.take(2).toSet(), deleted.toSet())
        dirs.take(2).forEach { assertFalse(it.exists()) }
        dirs.drop(2).forEach { assertTrue(it.exists()) }
    }

    @Test
    fun retentionStaysUnderBytesAndNeverDeletesASessionLiveInAnotherProcess() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(mutableSetOf(otherProcessPid)), UnconfinedTestDispatcher(testScheduler))
        val hour = 3_600_000L
        val dirs = (0 until 4).map { writeSession(paths, "a", 1_700_000_000_000L + it * hour, padBytes = 100_000) }
        val oldestLive = writeSession(paths, "a", 1_600_000_000_000L, padBytes = 100_000, ended = false, markerPid = otherProcessPid)
        val each = dirSize(dirs[3])

        val deleted = store.applyRetention(maxSessions = 20, maxBytes = each * 3 + 10)

        // The live one counts first, so only the newest two fit beside it.
        assertEquals(setOf(dirs[0], dirs[1]), deleted.toSet())
        assertTrue(oldestLive.exists())
        assertTrue(dirs[2].exists() && dirs[3].exists())

        assertEquals(setOf(dirs[2]), store.applyRetention(maxSessions = 0, maxBytes = 0).toSet())
        assertTrue(oldestLive.exists() && dirs[3].exists())
    }

    @Test
    fun newestFinishedSessionIsKeptEvenWhenItAloneIsOverTheLimit() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val hour = 3_600_000L
        val old = (0 until 3).map { writeSession(paths, "a", 1_700_000_000_000L + it * hour) }
        val crash = writeSession(paths, "b", 1_700_000_000_000L + 3 * hour, padBytes = 500_000)

        val deleted = store.applyRetention(maxSessions = 20, maxBytes = 100_000)

        assertEquals(old.toSet(), deleted.toSet())
        assertTrue(crash.exists())
    }

    @Test
    fun deadRecorderSessionGetsAnInferredEnd() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val startedAt = 1_700_000_000_000L
        val dir = writeSession(paths, "a", startedAt, frameCount = 301, ended = false, markerPid = otherProcessPid)
        val perf = listOf(sample(5_000_000_000L, thermal = 2), sample(9_000_000_000L, thermal = 2))
        File(dir, SessionFiles.PERF_CSV).writeText(PerfCsv.HEADER + "\n" + perf.joinToString("\n") { PerfCsv.formatRow(it) } + "\n")

        val stats = store.stats(dir)

        val record = DiagnosticsJson.readRecord(dir)!!
        // Frames run from 5.0 s to 9.8 s mono; the session started at 5.0 s.
        assertEquals(startedAt + 4_800, record.endedAtEpochMs)
        assertEquals(ExitReason.KILLED_BY_SYSTEM, record.exit!!.reason)
        assertTrue(record.endInferred)
        assertFalse(File(dir, SessionFiles.RECORDING_MARKER).exists())
        assertTrue(File(dir, SessionFiles.STATS_CACHE_JSON).isFile)
        assertEquals(4_800L, stats.durationMs)
        // MODERATE from 5.0 s lasts until the inferred end.
        assertEquals(4_800L, stats.throttledMs)
    }

    @Test
    fun deadRecorderWithNativeCrashIsANativeCrash() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val dir = writeSession(paths, "a", 1_700_000_000_000L, ended = false)
        File(dir, SessionFiles.NATIVE_CRASH_TXT).writeText("signal 11")
        store.stats(dir)
        assertEquals(ExitReason.NATIVE_CRASH, DiagnosticsJson.readRecord(dir)!!.exit!!.reason)
    }

    @Test
    fun sessionsListsNewestFirstAndFollowsTheWatcher() = runTest {
        val paths = FakePaths(tmp.root)
        val host = FakeStoreEnvironment(mutableSetOf(otherProcessPid))
        val store = FileSessionStore(paths, SessionRegistry(), host, UnconfinedTestDispatcher(testScheduler))
        val old = writeSession(paths, "a", 1_700_000_000_000L)
        writeSession(paths, "other", 1_700_000_200_000L)

        val emissions = Channel<List<SessionSummary>>(Channel.UNLIMITED)
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { store.sessions("a").collect { emissions.send(it) } }
        suspend fun next() = withTimeout(5_000) { emissions.receive() }

        assertEquals(listOf(old.absolutePath), next().map { it.dirPath })
        assertTrue(File(old, SessionFiles.STATS_CACHE_JSON).isFile)

        val running = writeSession(paths, "a", 1_700_000_100_000L, ended = false, markerPid = otherProcessPid)
        host.fire(paths.sessionsDir("a"), running.name)
        val withRunning = next()
        assertEquals(listOf(running.absolutePath, old.absolutePath), withRunning.map { it.dirPath })
        assertNull(withRunning[0].stats)
        assertNull(withRunning[0].endedAtEpochMs)

        host.fire(running, "perf.csv")
        assertTrue("unrelated files must not relist", emissions.tryReceive().isFailure)

        DiagnosticsJson.writeRecord(running, DiagnosticsJson.readRecord(running)!!.copy(exit = ExitInfo(0, null, ExitReason.NORMAL, 1_700_000_160_000L), endedAtEpochMs = 1_700_000_160_000L))
        File(running, SessionFiles.RECORDING_MARKER).delete()
        host.fire(running, SessionFiles.RECORDING_MARKER)
        val afterEnd = next()
        assertEquals(ExitReason.NORMAL, afterEnd[0].exit!!.reason)
        assertEquals(100L, afterEnd[0].stats!!.frameCount)

        job.cancel()
        job.join()
        assertTrue("watchers must be released", host.watchers.isEmpty())
    }

    @Test
    fun sessionsReconcilesWhenLiveProcessDiesAbruptlyWithoutFileEvents() = runTest {
        val paths = FakePaths(tmp.root)
        val host = FakeStoreEnvironment(mutableSetOf(otherProcessPid))
        val store = FileSessionStore(paths, SessionRegistry(), host, UnconfinedTestDispatcher(testScheduler), livePollMs = 500L)
        val running = writeSession(paths, "a", 1_700_000_000_000L, frameCount = 100, ended = false, markerPid = otherProcessPid)

        val emissions = Channel<List<SessionSummary>>(Channel.UNLIMITED)
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { store.sessions("a").collect { emissions.send(it) } }
        suspend fun next() = withTimeout(5_000) { emissions.receive() }

        val initial = next()
        assertEquals(1, initial.size)
        assertNull(initial[0].exit)
        assertNull(initial[0].endedAtEpochMs)

        advanceTimeBy(500L)
        runCurrent()
        assertTrue(emissions.tryReceive().isFailure)

        host.livePids.remove(otherProcessPid)
        advanceTimeBy(500L)
        runCurrent()

        val reconciled = next()
        assertEquals(1, reconciled.size)
        val summary = reconciled[0]
        assertNotNull(summary.exit)
        assertEquals(ExitReason.KILLED_BY_SYSTEM, summary.exit!!.reason)
        assertNotNull(summary.endedAtEpochMs)
        assertTrue(summary.stats!!.frameCount > 0L)
        assertTrue(DiagnosticsJson.readRecord(running)!!.endInferred)

        job.cancel()
        job.join()
        assertTrue("watchers must be released", host.watchers.isEmpty())
    }

    @Test
    fun stagingFoldersAreIgnored() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        File(paths.sessionsDir("a"), ".20231114-221320").mkdirs()
        assertEquals(emptyList<File>(), store.applyRetention(0, 0))
        assertTrue(File(paths.sessionsDir("a"), ".20231114-221320").exists())
    }

    @Test
    fun zipForShareWritesIntoShareCache() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val dir = writeSession(paths, "a", 1_700_000_000_000L, padBytes = 10)
        File(dir, "crash-reports").mkdirs()
        File(dir, "crash-reports/crash.txt").writeText("boom")
        store.stats(dir)

        val zip = store.zipForShare(dir, ShareRedaction(emptyMap()) { it })

        assertEquals(File(paths.cacheDir, "share"), zip.parentFile)
        val names = ZipFile(zip).use { z -> z.entries().toList().map { it.name }.toSet() }
        val base = dir.name
        assertEquals(setOf("$base/session.json", "$base/frames.bin", "$base/latest.log", "$base/crash-reports/crash.txt"), names)
    }

    @Test
    fun aSharedSessionLeavesOutTheAccountsSecrets() = runTest {
        val paths = FakePaths(tmp.root)
        val store = FileSessionStore(paths, SessionRegistry(), FakeStoreEnvironment(), UnconfinedTestDispatcher(testScheduler))
        val dir = writeSession(paths, "a", 1_700_000_000_000L, ended = false)
        val token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJwbGF5ZXIifQ.c2lnbmF0dXJlX2hlcmU"
        File(dir, "latest.log").writeText("[main] Setting user: Steve\n--accessToken $token --username Steve\n")
        File(dir, "dump.gz").outputStream().use { out -> java.util.zip.GZIPOutputStream(out).use { it.write(token.toByteArray()) } }

        val secrets = mapOf(token to SessionScrubber.TOKEN_LABEL, "Steve" to "<player>")
        val zip = store.zipForShare(dir, ShareRedaction(secrets, SessionScrubber(secrets)::scrub))

        val entries = ZipFile(zip).use { z -> z.entries().toList().associate { it.name.substringAfter('/') to z.getInputStream(it).readBytes() } }
        val log = entries.getValue("latest.log").decodeToString()
        assertFalse(log, token in log)
        assertFalse(log, "Steve" in log)
        assertFalse("dump.gz" in entries)
        assertTrue("frames.bin" in entries)
    }
}
