package com.phonelauncher.diagnostics

import com.phonelauncher.agent.AgentProtocol
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.engine.game.GameSessionOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRecorderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun recordsACompleteSessionFolder() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val jar = tmp.newFile("stats-agent.jar")
        val clock = FakeClock()
        val env = FakeEnvironment(clock, jar)
        val registry = SessionRegistry()
        val recorder = SessionRecorder(paths, env, registry, dispatcher)

        val session = recorder.start(sessionStart())
        assertEquals(File(paths.sessionsDir("inst1"), SessionFiles.folderName(clock.wall)), session.dir)
        assertTrue(registry.isActive(session.dir))
        assertEquals("${FakeEnvironment.PID}", File(session.dir, SessionFiles.RECORDING_MARKER).readText())
        assertTrue("session.json must exist as soon as the folder does", File(session.dir, SessionFiles.SESSION_JSON).isFile)
        assertEquals(listOf(session.dir.name), paths.sessionsDir("inst1").list()!!.toList())

        val agentArg = session.jvmArgs.single { it.startsWith("-javaagent:") }
        assertTrue(agentArg.startsWith("-javaagent:${jar.absolutePath}=port="))
        val port = agentArg.substringAfter("port=").substringBefore(',').toInt()
        val token = agentArg.substringAfter("token=")
        assertTrue(session.jvmArgs.contains("-Xlog:gc*:file=${File(session.dir, "gc.log").absolutePath}:uptime,level,tags"))

        val gameDir = tmp.newFolder("game")
        File(gameDir, "logs").mkdirs()
        File(gameDir, "logs/latest.log").writeText("[main] Loading Minecraft\n")
        val reports = File(gameDir, "crash-reports").apply { mkdirs() }
        File(reports, "crash-new.txt").writeText("new crash")
        File(reports, "crash-old.txt").apply { writeText("old crash") }.setLastModified(1_000)
        File(reports, "crash-last-attempt.txt").apply { writeText("last attempt") }.setLastModified(clock.wall - 2_000)
        File(reports, "crash-rounded.txt").apply { writeText("rounded") }.setLastModified(clock.wall - 500)

        val frames = syntheticFrames(600, 16_000_000L)
        session.attach(FakeHandle(FakeFrames(frames, perDrain = 100), gameDir))
        session.event(SessionEvent.RendererInit(clock.mono, clock.wall, RendererId.MOBILEGLUES, "4.6"))
        session.event(SessionEvent.FirstFrame(frames[0], clock.wall))

        Socket(InetAddress.getByName("127.0.0.1"), port).use { agent ->
            agent.getOutputStream().write((AgentProtocol.hello(token) + AgentProtocol.sample(1, 2_000_000, 3_000_000, 4_000_000, 5, 6)).toByteArray())
            agent.getOutputStream().flush()
            Thread.sleep(100)
            repeat(12) {
                clock.mono += 250_000_000
                advanceTimeBy(250)
                runCurrent()
            }
        }

        session.close(ExitInfo(exitCode = 0, signal = null, reason = ExitReason.NORMAL, endedAtEpochMs = clock.wall + 3_000))
        session.awaitClosed()
        val dir = session.dir

        assertFalse(registry.isActive(dir))
        assertFalse(File(dir, SessionFiles.RECORDING_MARKER).exists())
        assertTrue(env.signalsClosed)
        for (name in listOf("session.json", "frames.bin", "perf.csv", "events.jsonl", "latest.log", "logcat.txt")) {
            assertTrue("$name missing", File(dir, name).isFile)
        }
        assertFalse(File(dir, SessionFiles.NATIVE_CRASH_TXT).exists())
        assertEquals(listOf("crash-new.txt", "crash-rounded.txt"), File(dir, "crash-reports").list()!!.sorted())
        assertEquals("[main] Loading Minecraft\n", File(dir, "latest.log").readText())

        assertArrayEquals(frames, readFrames(File(dir, "frames.bin")))

        val perfLines = File(dir, "perf.csv").readLines()
        assertEquals(PerfCsv.HEADER, perfLines.first())
        val perf = PerfCsv.parse(File(dir, "perf.csv").readText())
        assertTrue("expected a row every 500 ms, got ${perf.size}", perf.size >= 6)
        assertEquals(2_000_000L, perf.first().heapUsedBytes)
        assertEquals(4_000_000L, perf.first().heapMaxBytes)
        assertEquals(5L, perf.first().gcCount)

        val events = DiagnosticsJson.decodeEvents(File(dir, "events.jsonl").readText())
        assertEquals(1, events.count { it is SessionEvent.FirstFrame })
        assertEquals(frames[0], events.filterIsInstance<SessionEvent.FirstFrame>().single().monoNanos)
        assertTrue(events.any { it is SessionEvent.TrimMemory && it.level == 15 })
        assertTrue(events.any { it is SessionEvent.RendererInit })
        assertEquals(1, events.count { it is SessionEvent.LowMemory })
        assertFalse(events.any { it is SessionEvent.Note })

        val record = DiagnosticsJson.readRecord(dir)!!
        assertEquals(ExitReason.NORMAL, record.exit!!.reason)
        assertEquals(0, record.exit!!.exitCode)
        assertEquals(clock.wall + 3_000, record.endedAtEpochMs)
        assertEquals(600L, record.framesRecorded)
        assertEquals(3L, record.framesDropped)
        assertTrue(record.agentConnected)
        assertTrue(record.gcLogEnabled)
        assertEquals("abc123", record.start.mods.single().sha1)

        val stats = FileSessionStore(paths, registry, FakeStoreEnvironment(), dispatcher).stats(dir)
        assertEquals(600L, stats.frameCount)
        assertEquals(62.5, stats.avgFps, 1e-9)
        assertEquals(3_000L, stats.durationMs)
    }

    @Test
    fun closeBeforeAttachStillFinishes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val env = FakeEnvironment(FakeClock(), agentJar = null)
        val session = SessionRecorder(paths, env, SessionRegistry(), dispatcher).start(sessionStart(javaMajor = 8))

        assertFalse(session.jvmArgs.any { it.startsWith("-javaagent") })
        assertEquals(listOf("-Xloggc:${File(session.dir, "gc.log").absolutePath}", "-XX:+PrintGCDetails"), session.jvmArgs)

        session.close(ExitInfo(1, null, ExitReason.LAUNCH_FAILED, 1))
        session.awaitClosed()
        val record = DiagnosticsJson.readRecord(session.dir)!!
        assertEquals(ExitReason.LAUNCH_FAILED, record.exit!!.reason)
        assertEquals(0, readFrames(File(session.dir, "frames.bin")).size)
        assertFalse("nothing is sampled before a game is attached", File(session.dir, "perf.csv").exists())
        assertTrue(File(session.dir, "logcat.txt").isFile)
    }

    @Test
    fun runtimeOverridePicksTheGcFlags() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val recorder = SessionRecorder(FakePaths(tmp.newFolder("root")), FakeEnvironment(FakeClock(), null), SessionRegistry(), dispatcher)
        val java8 = recorder.start(sessionStart(javaMajor = 17, runtimeMajor = 8))
        assertEquals(listOf("-Xloggc:${File(java8.dir, "gc.log").absolutePath}", "-XX:+PrintGCDetails"), java8.jvmArgs)
        val java21 = recorder.start(sessionStart(javaMajor = 8, runtimeMajor = 21))
        assertEquals(listOf("-Xlog:gc*:file=${File(java21.dir, "gc.log").absolutePath}:uptime,level,tags"), java21.jvmArgs)
        for (s in listOf(java8, java21)) {
            s.close(ExitInfo(0, null, ExitReason.NORMAL, 0))
            s.awaitClosed()
        }
    }

    @Test
    fun diagnosticsBindsTheGameSessionOpener() {
        val binding = DiagnosticsModule::class.java.declaredMethods.single { it.returnType == GameSessionOpener::class.java }
        assertEquals(listOf(SessionRecorder::class.java), binding.parameterTypes.toList())
        assertTrue(binding.isAnnotationPresent(dagger.Binds::class.java))
    }

    /** The launcher starts the folder, the :game process records into it, and the launcher writes its exit last. */
    @Test
    fun gameProcessTakesTheRecordingOver() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val clock = FakeClock()
        val launcherEnv = FakeEnvironment(clock, tmp.newFile("stats-agent.jar"))
        val gameEnv = FakeEnvironment(clock, null, pid = GAME_PID)
        val launcher = SessionRecorder(paths, launcherEnv, SessionRegistry(), dispatcher).start(sessionStart())
        val dir = launcher.dir
        val agentArg = launcher.jvmArgs.single { it.startsWith("-javaagent:") }
        val port = agentArg.substringAfter("port=").substringBefore(',').toInt()
        val token = agentArg.substringAfter("token=")
        assertTrue(File(dir, SessionFiles.AGENT_HANDOFF).isFile)
        val tick = {
            clock.mono += 250_000_000
            advanceTimeBy(250)
            runCurrent()
        }
        tick()

        val game = SessionRecorder(paths, gameEnv, SessionRegistry(), dispatcher).open(dir, sessionStart())
        assertFalse("the handoff is read once", File(dir, SessionFiles.AGENT_HANDOFF).exists())
        assertEquals("$GAME_PID", File(dir, SessionFiles.RECORDING_MARKER).readText())
        val gameDir = tmp.newFolder("game")
        val frames = syntheticFrames(240, 16_666_667L, start = clock.mono)
        game.attach(FakeHandle(FakeFrames(frames, perDrain = 15), gameDir))
        repeat(4) { tick() }

        Socket(InetAddress.getByName("127.0.0.1"), port).use { agent ->
            agent.getOutputStream().write((AgentProtocol.hello(token) + AgentProtocol.sample(1, 2_000_000, 3_000_000, 4_000_000, 5, 6)).toByteArray())
            agent.getOutputStream().flush()
            Thread.sleep(100)
            repeat(4) { tick() }
        }
        assertTrue("live stats follow the game's frames.bin", launcher.live.value.fps > 50f)
        launcher.event(SessionEvent.Note(clock.mono, clock.wall, "launcher", "from the launcher"))

        game.close(ExitInfo(0, null, ExitReason.NORMAL, 1))
        tick()
        game.awaitClosed()
        launcher.close(ExitInfo(null, 9, ExitReason.HUNG, 2))
        tick()
        launcher.awaitClosed()

        val record = DiagnosticsJson.readRecord(dir)!!
        assertEquals(ExitReason.HUNG, record.exit!!.reason)
        assertEquals(2L, record.endedAtEpochMs)
        assertEquals(frames.size.toLong(), record.framesRecorded)
        assertTrue("the game's recorder took the agent's port", record.agentConnected)
        assertTrue(record.gcLogEnabled)
        assertFalse("the launcher never watches its own signals", launcherEnv.signalsClosed)
        assertTrue(gameEnv.signalsClosed)
        assertTrue(PerfCsv.parse(File(dir, "perf.csv").readText()).isNotEmpty())
        val events = DiagnosticsJson.decodeEvents(File(dir, "events.jsonl").readText())
        assertTrue(events.any { it is SessionEvent.TrimMemory })
        assertEquals("from the launcher", events.filterIsInstance<SessionEvent.Note>().last().message)
        assertFalse(File(dir, SessionFiles.RECORDING_MARKER).exists())
    }

    /** A game that died mid-recording leaves no exit; the launcher finishes the folder from what is on disk. */
    @Test
    fun launcherFinishesAFolderTheGameLeftOpen() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val clock = FakeClock()
        val launcher = SessionRecorder(paths, FakeEnvironment(clock, null), SessionRegistry(), dispatcher).start(sessionStart())
        val dir = launcher.dir
        File(dir, SessionFiles.RECORDING_MARKER).writeText("$GAME_PID")
        FramesWriter(File(dir, SessionFiles.FRAMES_BIN)).use { it.append(syntheticFrames(30, 16_000_000L), 30) }
        File(dir, SessionFiles.EVENTS_JSONL).writeText("{\"type\":\"cut")
        File(paths.gameDir("inst1"), "logs").mkdirs()
        File(paths.gameDir("inst1"), "logs/latest.log").writeText("last words")

        launcher.event(SessionEvent.Note(clock.mono, clock.wall, "launcher", "after the crash"))
        launcher.close(ExitInfo(null, 11, ExitReason.NATIVE_CRASH, 5))
        advanceTimeBy(250)
        runCurrent()
        launcher.awaitClosed()

        val record = DiagnosticsJson.readRecord(dir)!!
        assertEquals(ExitReason.NATIVE_CRASH, record.exit!!.reason)
        assertEquals(30L, record.framesRecorded)
        assertEquals("last words", File(dir, "latest.log").readText())
        assertTrue(File(dir, "logcat.txt").isFile)
        assertEquals("after the crash", DiagnosticsJson.decodeEvents(File(dir, "events.jsonl").readText()).filterIsInstance<SessionEvent.Note>().single().message)
        assertFalse(File(dir, SessionFiles.RECORDING_MARKER).exists())
    }

    @Test
    fun awaitClosedReturnsOnlyOnceTheFolderIsComplete() {
        val paths = FakePaths(tmp.newFolder("root"))
        val env = FakeEnvironment(FakeClock(), agentJar = null, logcatDelayMs = 400)
        val session = SessionRecorder(paths, env, SessionRegistry(), Dispatchers.IO).start(sessionStart())
        val gameDir = tmp.newFolder("game")
        File(gameDir, "logs").mkdirs()
        File(gameDir, "logs/latest.log").writeText("log")
        session.attach(FakeHandle(FakeFrames(syntheticFrames(10, 16_000_000L)), gameDir))

        runBlocking {
            session.close(ExitInfo(0, null, ExitReason.NORMAL, 99))
            val t0 = System.nanoTime()
            withTimeout(10_000) { session.awaitClosed() }
            assertTrue("returned before the slow logcat finished", System.nanoTime() - t0 >= 300_000_000L)
        }
        val record = DiagnosticsJson.readRecord(session.dir)!!
        assertEquals(99L, record.exit!!.endedAtEpochMs)
        assertEquals("log", File(session.dir, "latest.log").readText())
        assertEquals("fake logcat\n", File(session.dir, "logcat.txt").readText())
        assertFalse(File(session.dir, SessionFiles.RECORDING_MARKER).exists())
        assertEquals(10, readFrames(File(session.dir, "frames.bin")).size)
    }

    @Test
    fun unknownJavaVersionGetsJava8GcFlags() {
        assertEquals(listOf("-Xloggc:/x/gc.log", "-XX:+PrintGCDetails"), SessionRecorder.gcLogArgs(File("/x/gc.log"), null))
        assertEquals(listOf("-Xlog:gc*:file=/x/gc.log:uptime,level,tags"), SessionRecorder.gcLogArgs(File("/x/gc.log"), 17))
    }

    private companion object {
        const val GAME_PID = 777
    }

    @Test
    fun sameSecondGetsASuffix() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val recorder = SessionRecorder(paths, FakeEnvironment(FakeClock(), null), SessionRegistry(), dispatcher)
        val a = recorder.start(sessionStart())
        val b = recorder.start(sessionStart())
        assertEquals(a.dir.name + "-2", b.dir.name)
        a.close(ExitInfo(0, null, ExitReason.NORMAL, 0))
        b.close(ExitInfo(0, null, ExitReason.NORMAL, 0))
        a.awaitClosed()
        b.awaitClosed()
    }

    @Test
    fun finalPerfSampleAndHeapPublishKeepLastAgentTelemetryAfterSocketEof() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = FakePaths(tmp.newFolder("root"))
        val clock = FakeClock()
        val env = FakeEnvironment(clock, tmp.newFile("stats-agent.jar"))
        val session = SessionRecorder(paths, env, SessionRegistry(), dispatcher).start(sessionStart())

        val agentArg = session.jvmArgs.single { it.startsWith("-javaagent:") }
        val port = agentArg.substringAfter("port=").substringBefore(',').toInt()
        val token = agentArg.substringAfter("token=")

        val publishedHeaps = mutableListOf<Pair<Long, Long>>()
        val delegateFrames = FakeFrames(syntheticFrames(10, 16_000_000L))
        val frames = object : com.phonelauncher.core.model.FrameTimeSource by delegateFrames {
            override fun publishHeap(usedBytes: Long, maxBytes: Long) {
                publishedHeaps += usedBytes to maxBytes
            }
        }
        val gameDir = tmp.newFolder("game")
        session.attach(FakeHandle(frames, gameDir))
        clock.mono += 250_000_000
        advanceTimeBy(250)
        runCurrent()

        Socket(InetAddress.getByName("127.0.0.1"), port).use { agent ->
            agent.getOutputStream().write((AgentProtocol.hello(token) + AgentProtocol.sample(1, 5_000_000, 6_000_000, 8_000_000, 9, 25)).toByteArray())
            agent.getOutputStream().flush()
            Thread.sleep(100)
        }
        // Close the agent socket immediately before finish(), without running a periodic sample tick first.
        session.close(ExitInfo(0, null, ExitReason.NORMAL, clock.wall + 1_000))
        session.awaitClosed()

        val perf = PerfCsv.parse(File(session.dir, "perf.csv").readText())
        assertTrue(perf.isNotEmpty())
        assertEquals(5_000_000L, perf.last().heapUsedBytes)
        assertEquals(8_000_000L, perf.last().heapMaxBytes)
        assertEquals(9L, perf.last().gcCount)
        assertTrue(publishedHeaps.contains(5_000_000L to 8_000_000L))
    }
}
