package com.phonelauncher.diagnostics

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class RecorderOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(context.filesDir, "diag-test-${SystemClock.elapsedRealtimeNanos()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun thirtySecondSessionWithRealSamplerAndAgentSocket() = runBlocking {
        val paths = DevicePaths(root)
        paths.ensureCreated()
        Log.i(TAG, "measuring the idle process for ${RUN_MS / 1000} s")
        val baseline = processCpuPct(RUN_MS) {}
        val env = AndroidSessionEnvironment(context, paths)
        val dispatcher = CpuMeteringDispatcher(Dispatchers.IO)
        val registry = SessionRegistry()
        val recorder = SessionRecorder(paths, env, registry, dispatcher)

        val session = recorder.start(sessionStart())
        val agentArg = session.jvmArgs.single { it.startsWith("-javaagent:") }
        val jar = File(agentArg.removePrefix("-javaagent:").substringBefore('='))
        ZipFile(jar).use { z ->
            val manifest = z.getInputStream(z.getEntry("META-INF/MANIFEST.MF")).bufferedReader().readText()
            assertTrue(manifest.contains("Premain-Class: com.phonelauncher.agent.StatsAgent"))
            assertNotNull(z.getEntry("com/phonelauncher/agent/StatsAgent.class"))
        }
        val port = agentArg.substringAfter("port=").substringBefore(',').toInt()
        val token = agentArg.substringAfter("token=")

        val gameDir = File(root, "game")
        File(gameDir, "logs").mkdirs()
        File(gameDir, "logs/latest.log").writeText("[Render thread/INFO]: Backend library: LWJGL\n")
        File(gameDir, "crash-reports").mkdirs()
        File(gameDir, "crash-reports/crash-test.txt").writeText("---- Minecraft Crash Report ----\n")

        assertTrue(File(session.dir, SessionFiles.RECORDING_MARKER).isFile)
        val frames = RealtimeFrames()
        val wallStart = SystemClock.elapsedRealtimeNanos()
        session.attach(DeviceHandle(frames, gameDir))
        session.event(SessionEvent.RendererInit(System.nanoTime(), System.currentTimeMillis(), RendererId.MOBILEGLUES, "4.6"))
        val agent = FakeAgentClient(port, token).apply { start() }
        Log.i(TAG, "recording for ${RUN_MS / 1000} s")

        val withRecorder = processCpuPct(RUN_MS) {}
        agent.stop = true
        agent.join(2_000)
        session.close(ExitInfo(0, null, ExitReason.NORMAL, System.currentTimeMillis()))
        withTimeout(20_000) { session.awaitClosed() }
        val wallNs = SystemClock.elapsedRealtimeNanos() - wallStart

        val dir = session.dir
        assertFalse(registry.isActive(dir))
        assertFalse(File(dir, SessionFiles.RECORDING_MARKER).exists())
        for (name in listOf("session.json", "frames.bin", "perf.csv", "events.jsonl", "latest.log", "logcat.txt", "crash-reports/crash-test.txt")) {
            assertTrue("$name missing", File(dir, name).isFile)
        }
        assertFalse(File(dir, SessionFiles.NATIVE_CRASH_TXT).exists())
        assertTrue("logcat.txt is empty", File(dir, "logcat.txt").length() > 0)

        val recorded = readFrames(File(dir, "frames.bin"))
        assertEquals(frames.produced.get(), recorded.size.toLong())
        assertTrue("only ${recorded.size} frames", recorded.size > RUN_MS / 1000 * 55)

        val perf = PerfCsv.parse(File(dir, "perf.csv").readText())
        assertTrue("only ${perf.size} perf rows", perf.size >= RUN_MS / 500 - 4)

        val record = DiagnosticsJson.readRecord(dir)!!
        assertTrue(record.agentConnected)
        assertEquals(recorded.size.toLong(), record.framesRecorded)

        val events = DiagnosticsJson.decodeEvents(File(dir, "events.jsonl").readText())
        assertEquals(1, events.count { it is SessionEvent.FirstFrame })

        val cpuPctOfOneCore = dispatcher.cpuNanos.get() * 100.0 / wallNs
        val cores = Runtime.getRuntime().availableProcessors()
        val readable = PerfCsv.COLUMNS.mapIndexed { i, col -> col to perf.count { hasValue(it, i) } }
        val report = buildString {
            appendLine("api=${Build.VERSION.SDK_INT} device=${Build.MODEL} cores=$cores")
            appendLine("recorder cpu=%.3f%% of one core (%.4f%% of all cores), %d tasks, %d frames, %d perf rows, %d agent lines"
                .format(cpuPctOfOneCore, cpuPctOfOneCore / cores, dispatcher.tasks.get(), recorded.size, perf.size, agent.sent.get()))
            appendLine("whole process cpu: idle=%.3f%% with recorder=%.3f%% delta=%.3f%% of one core (includes the stand-in agent thread and the frame fake)"
                .format(baseline, withRecorder, withRecorder - baseline))
            appendLine("stand-in agent thread cpu=%.3f%% of one core; delta without it=%.3f%%"
                .format(agent.cpuNanos * 100.0 / (RUN_MS * 1e6), withRecorder - baseline - agent.cpuNanos * 100.0 / (RUN_MS * 1e6)))
            appendLine("pss call cost=%.2f ms".format(pssCostMs()))
            appendLine("events=" + events.groupingBy { it::class.simpleName }.eachCount())
            readable.forEach { (col, n) -> appendLine("column $col: ${if (n > 0) "readable" else "unavailable"} ($n/${perf.size})") }
        }
        report.lines().forEach { Log.i(TAG, it) }

        val mustHave = mutableListOf(
            "mono_ns", "rss_kb", "pss_kb", "avail_mem_bytes", "low_memory", "heap_used_bytes", "heap_committed_bytes",
            "heap_max_bytes", "gc_count", "gc_time_ms", "thread_count", "process_cpu_pct", "battery_pct", "charging",
        )
        if (Build.VERSION.SDK_INT >= 29) mustHave += "thermal_status"
        val missing = readable.filter { (col, n) -> col in mustHave && n == 0 }.map { it.first }
        assertTrue("columns with no values: $missing", missing.isEmpty())
        assertTrue("recorder used %.3f%% of one core".format(cpuPctOfOneCore), cpuPctOfOneCore < 1.0)
    }

    private fun hasValue(s: com.phonelauncher.core.model.PerfSample, column: Int): Boolean {
        val cells = PerfCsv.formatRow(s).split(',')
        return cells[column].replace(PerfCsv.CORE_SEPARATOR.toString(), "").isNotEmpty()
    }

    /** Process CPU over [ms] from /proc/self/stat, as % of one core. */
    private fun processCpuPct(ms: Long, during: () -> Unit): Double {
        val hz = Os.sysconf(OsConstants._SC_CLK_TCK).toDouble()
        val t0 = ProcParse.cpuTicks(File("/proc/self/stat").readText())!!
        val w0 = SystemClock.elapsedRealtimeNanos()
        during()
        Thread.sleep(ms)
        val t1 = ProcParse.cpuTicks(File("/proc/self/stat").readText())!!
        val w1 = SystemClock.elapsedRealtimeNanos()
        return (t1 - t0) / hz / ((w1 - w0) / 1e9) * 100.0
    }

    private fun pssCostMs(): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        repeat(5) { Debug.getPss() }
        return (SystemClock.elapsedRealtimeNanos() - start) / 5 / 1e6
    }

    companion object {
        const val TAG = "PLDiagTest"
        const val RUN_MS = 30_000L
    }
}
