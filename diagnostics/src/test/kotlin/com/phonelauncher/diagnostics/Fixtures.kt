package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class FakePaths(override val root: File) : LauncherPaths {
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

class FakeClock(var mono: Long = 1_000_000_000L, var wall: Long = 1_700_000_000_000L) : DiagnosticsClock {
    override fun monoNanos() = mono
    override fun wallMs() = wall
}

/** Hands out [timestamps] in batches; each drain returns everything not yet drained up to [perDrain]. */
class FakeFrames(private val timestamps: LongArray, private val perDrain: Int = Int.MAX_VALUE) : FrameTimeSource {
    private var pos = 0
    override val capacity = FrameTimeSource.RING_CAPACITY
    override fun drain(out: LongArray): Int {
        val n = minOf(out.size, timestamps.size - pos, perDrain)
        System.arraycopy(timestamps, pos, out, 0, n)
        pos += n
        return n
    }
    override fun droppedCount() = 3L
}

class FakeHandle(override val frames: FrameTimeSource, override val gameDir: File) : GameHandle {
    override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
    override suspend fun awaitExit() = ExitInfo(0, null, com.phonelauncher.core.model.ExitReason.NORMAL, 0)
    override fun stop() = Unit
}

class FakeStoreEnvironment(val livePids: MutableSet<Int> = mutableSetOf()) : StoreEnvironment {
    val watchers = java.util.concurrent.CopyOnWriteArrayList<Pair<List<File>, (File, String?) -> Unit>>()
    override fun isOurProcess(pid: Int) = pid in livePids
    override fun watch(dirs: List<File>, onChange: (dir: File, name: String?) -> Unit): AutoCloseable {
        val entry = dirs to onChange
        watchers += entry
        return AutoCloseable { watchers.remove(entry) }
    }

    /** Simulates the OS reporting [name] changed in [dir]. */
    fun fire(dir: File, name: String?) = watchers.filter { (dirs, _) -> dir in dirs }.forEach { it.second(dir, name) }
}

class FakeEnvironment(
    override val clock: FakeClock,
    private val agentJar: File?,
    private val logcatDelayMs: Long = 0,
    private val pid: Int = PID,
) : SessionEnvironment {
    var samples = 0
    var signalsClosed = false

    override fun openProbe(): PerfProbe = object : PerfProbe {
        override fun sample(monoNanos: Long): PerfSample {
            samples++
            return sample(monoNanos, lowMemory = samples >= 3, thermal = if (samples >= 2) 3 else 1)
        }
        override fun close() = Unit
    }

    override fun watchSignals(sink: (SessionEvent) -> Unit): AutoCloseable {
        sink(SessionEvent.TrimMemory(clock.mono, clock.wall, 15))
        return AutoCloseable { signalsClosed = true }
    }

    override fun installAgentJar() = agentJar

    override fun dumpLogcat(target: File): Boolean {
        if (logcatDelayMs > 0) Thread.sleep(logcatDelayMs)
        target.writeText("fake logcat\n")
        return true
    }

    override fun myPid() = pid

    override fun isAlive(pid: Int) = false

    companion object {
        const val PID = 4242
    }
}

fun sample(monoNanos: Long, lowMemory: Boolean? = false, thermal: Int? = 1, heap: Long? = null) = PerfSample(
    monoNanos = monoNanos,
    rssKb = 812_000,
    pssKb = null,
    availMemBytes = 2_000_000_000,
    lowMemory = lowMemory,
    heapUsedBytes = heap,
    heapCommittedBytes = null,
    heapMaxBytes = null,
    gcCount = null,
    gcTimeMs = null,
    threadCount = 64,
    processCpuPct = 123.456,
    cpuFreqKhz = listOf(1_800_000L, null, 2_400_000L),
    batteryPct = 80,
    batteryTempC = 36.5,
    charging = false,
    thermalStatus = thermal,
    thermalHeadroom = null,
    gpuBusyPct = null,
)

fun sessionStart(instanceId: String = "inst1", javaMajor: Int? = 21, runtimeMajor: Int? = null) = SessionStart(
    instance = Instance(
        id = instanceId,
        name = "Test",
        minecraftVersion = "1.21.1",
        loader = Loader.FABRIC,
        javaMajorVersion = javaMajor,
        createdAtEpochMs = 0,
    ),
    device = DeviceProfile(
        manufacturer = "Acme",
        model = "Phone",
        socModel = "SM8550",
        hardware = "qcom",
        androidSdk = 34,
        androidRelease = "14",
        buildFingerprint = "acme/phone/1",
        abis = listOf(com.phonelauncher.core.model.Abi.ARM64_V8A),
        is64Bit = true,
        cpuCores = 8,
        cpuMaxFreqKhz = List(8) { null },
        totalMemBytes = 8L shl 30,
        gpu = null,
        vulkan = null,
        thermalHeadroomAvailable = true,
        scannedAtEpochMs = 0,
    ),
    config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2880, emptyList(), emptyMap(), emptyList()),
    mods = listOf(InstalledMod("sodium.jar", true, "abc123", 1000, verdict = CompatVerdict(Level.WORKS, emptyList(), emptyList()))),
    appVersion = "0.1.0",
    runtimeMajor = runtimeMajor,
)

/** Evenly spaced frames, with the given gaps replaced at the given frame indexes. */
fun syntheticFrames(count: Int, frameNs: Long, spikes: Map<Int, Long> = emptyMap(), start: Long = 5_000_000_000L): LongArray {
    val out = LongArray(count)
    out[0] = start
    for (i in 1 until count) out[i] = out[i - 1] + (spikes[i - 1] ?: frameNs)
    return out
}
