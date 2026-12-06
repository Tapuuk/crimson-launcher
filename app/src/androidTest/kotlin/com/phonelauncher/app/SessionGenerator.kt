package com.phonelauncher.app

import android.os.Process
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.diagnostics.DiagnosticsClock
import com.phonelauncher.diagnostics.PerfProbe
import com.phonelauncher.diagnostics.SessionEnvironment
import com.phonelauncher.diagnostics.SessionRecorder
import com.phonelauncher.diagnostics.SessionRegistry
import com.phonelauncher.diagnostics.StoreEnvironment
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

class TestPaths(override val root: File) : LauncherPaths {
    override val instancesDir = File(root, "instances")
    override val sessionsDir = File(root, "sessions")
    override val runtimesDir = File(root, "runtimes")
    override val librariesDir = File(root, "libraries")
    override val assetsDir = File(root, "assets")
    override val versionsDir = File(root, "versions")
    override val cacheDir = File(root, "cache")
    override fun gameDir(instanceId: String) = File(instancesDir, "$instanceId/game")
    override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
    override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
    override suspend fun ensureCreated() {
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

object QuietStoreEnvironment : StoreEnvironment {
    override fun isOurProcess(pid: Int) = false
    override fun watch(dirs: List<File>, onChange: (dir: File, name: String?) -> Unit) = AutoCloseable {}
}

/**
 * Writes a real session folder through the :diagnostics recorder on virtual time: a frame source that
 * presents ~60 FPS with jitter, a few stutters, one [hitchMs] hitch at [hitchAtS] and slower frames once
 * the phone gets hot; a perf row every 500 ms; about 50 events.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object SessionGenerator {
    const val MONO0 = 10_000_000_000L

    fun generate(
        paths: LauncherPaths,
        instanceId: String,
        startWallMs: Long,
        durationS: Int,
        exit: ExitReason,
        hitchAtS: Double? = null,
        hitchMs: Long = 500,
    ): File {
        lateinit var dir: File
        runTest(timeout = 10.minutes) {
            val clock = VirtualClock(testScheduler, startWallMs)
            val durationMs = durationS * 1000L
            val env = GenEnvironment(clock, durationMs)
            val session = SessionRecorder(paths, env, SessionRegistry(), StandardTestDispatcher(testScheduler)).start(start(instanceId))
            val frames = GeneratedFrames(clock, MONO0 + 4_000_000_000L, MONO0 + durationMs * 1_000_000, hitchAtS, hitchMs, instanceId.hashCode())
            session.attach(Handle(frames))
            val events = events(durationMs, startWallMs).toMutableList()
            var t = 0L
            while (t < durationMs) {
                advanceTimeBy(250)
                runCurrent()
                t += 250
                while (events.isNotEmpty() && events.first().first <= t) session.event(events.removeAt(0).second)
            }
            session.close(ExitInfo(if (exit == ExitReason.NORMAL) 0 else 1, null, exit, clock.wallMs()))
            session.awaitClosed()
            dir = session.dir
        }
        return dir
    }

    private fun start(instanceId: String): SessionStart = SessionStart(
        instance = FakeData.instances.first().copy(id = instanceId),
        device = FakeData.device,
        config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2944, emptyList(), emptyMap(), emptyList()),
        mods = emptyList(),
        appVersion = "test",
    )

    private fun events(durationMs: Long, wall0: Long): List<Pair<Long, SessionEvent>> {
        fun at(ms: Long) = MONO0 + ms * 1_000_000
        val out = ArrayList<Pair<Long, SessionEvent>>()
        out += 2_000L to SessionEvent.RendererInit(at(2_000), wall0 + 2_000, RendererId.MOBILEGLUES, "3.2")
        var ms = 90_000L
        var n = 0
        while (ms < durationMs) {
            out += ms to SessionEvent.TrimMemory(at(ms), wall0 + ms, if (n % 3 == 2) 15 else 5)
            ms += 90_000
            n++
        }
        listOf(0.4 to 1, 0.7 to 2, 0.85 to 3, 0.93 to 2).forEach { (p, s) ->
            val m = (durationMs * p).toLong()
            out += m to SessionEvent.ThermalStatus(at(m), wall0 + m, s)
        }
        listOf(0.2, 0.55, 0.8).forEach { p ->
            val m = (durationMs * p).toLong()
            out += m to SessionEvent.AppBackground(at(m), wall0 + m)
            out += (m + 8_000) to SessionEvent.AppForeground(at(m + 8_000), wall0 + m + 8_000)
        }
        val low = (durationMs * 0.62).toLong()
        out += low to SessionEvent.LowMemory(at(low), wall0 + low, 180L * 1024 * 1024)
        return out.sortedBy { it.first }
    }

    private class VirtualClock(private val scheduler: TestCoroutineScheduler, private val wall0: Long) : DiagnosticsClock {
        override fun monoNanos() = MONO0 + scheduler.currentTime * 1_000_000
        override fun wallMs() = wall0 + scheduler.currentTime
    }

    private class Handle(override val frames: FrameTimeSource) : GameHandle {
        override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
        override val gameDir = File("/nonexistent")
        override suspend fun awaitExit() = ExitInfo(0, null, ExitReason.NORMAL, 0)
        override fun stop() = Unit
    }

    private class GeneratedFrames(
        private val clock: DiagnosticsClock,
        startNs: Long,
        private val endNs: Long,
        hitchAtS: Double?,
        private val hitchMs: Long,
        seed: Int,
    ) : FrameTimeSource {
        override val capacity = FrameTimeSource.RING_CAPACITY
        private val r = Random(seed)
        private var next = startNs
        private var hitchAt = hitchAtS?.let { MONO0 + (it * 1e9).toLong() } ?: Long.MAX_VALUE
        private val span = (endNs - startNs).toDouble()
        private val start = startNs

        override fun drain(out: LongArray): Int {
            val now = minOf(clock.monoNanos(), endNs)
            var n = 0
            while (n < out.size && next <= now) {
                out[n++] = next
                val progress = (next - start) / span
                var ms = (if (progress > 0.7) 19.5 else 16.67) + r.nextDouble(-0.8, 0.8) + sin(progress * 60) * 0.4
                if (r.nextDouble() < 0.0008) ms += r.nextDouble(25.0, 70.0)
                if (next >= hitchAt) {
                    ms = hitchMs.toDouble()
                    hitchAt = Long.MAX_VALUE
                }
                next += (ms * 1_000_000).toLong()
            }
            return n
        }

        override fun droppedCount() = 0L
    }

    private class GenEnvironment(override val clock: DiagnosticsClock, private val durationMs: Long) : SessionEnvironment {
        override fun openProbe(): PerfProbe = object : PerfProbe {
            private val maxHeap = 2_944L * 1024 * 1024
            private var heap = 700L * 1024 * 1024
            private var gc = 0L
            override fun sample(monoNanos: Long): PerfSample {
                val p = (monoNanos - MONO0) / 1e6 / durationMs
                heap += ((p * 9_000).toLong() % 23 + 6) * 1024 * 1024
                if (heap > maxHeap * 0.8) {
                    heap = (maxHeap * 0.38).toLong()
                    gc++
                }
                val thermal = when {
                    p > 0.93 -> 2
                    p > 0.85 -> 3
                    p > 0.7 -> 2
                    p > 0.4 -> 1
                    else -> 0
                }
                val big = when (thermal) {
                    0 -> 2_840_000L
                    1 -> 2_420_000L
                    2 -> 1_960_000L
                    else -> 1_500_000L
                }
                return PerfSample(
                    monoNanos = monoNanos, rssKb = heap / 1024 + 900_000, pssKb = heap / 1024 + 850_000,
                    availMemBytes = 2_400L * 1024 * 1024 - heap / 3, lowMemory = false,
                    heapUsedBytes = heap, heapCommittedBytes = maxHeap * 8 / 10, heapMaxBytes = maxHeap,
                    gcCount = gc, gcTimeMs = gc * 31, threadCount = 64, processCpuPct = 150.0,
                    cpuFreqKhz = listOf(1_800_000L, 1_800_000L, 1_800_000L, 1_800_000L, big - 400_000, big - 400_000, big - 200_000, big),
                    batteryPct = (90 - p * 30).toInt(), batteryTempC = 31.0 + p * 10, charging = false,
                    thermalStatus = thermal, thermalHeadroom = 0.3 + p * 0.7, gpuBusyPct = null,
                )
            }
            override fun close() = Unit
        }

        override fun watchSignals(sink: (SessionEvent) -> Unit) = AutoCloseable {}
        override fun installAgentJar(): File? = null
        override fun dumpLogcat(target: File): Boolean {
            target.writeText("generated session\n")
            return true
        }
        override fun myPid() = Process.myPid()
    }
}

