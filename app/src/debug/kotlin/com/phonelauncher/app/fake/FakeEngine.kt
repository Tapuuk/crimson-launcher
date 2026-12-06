package com.phonelauncher.app.fake

import com.phonelauncher.app.di.AppScope
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.RuntimeDownload
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.VersionRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Lets tests and the debug demo run the fakes without their simulated waits. */
@Singleton
class FakeTiming @Inject constructor() {
    var scale: Double = 1.0

    suspend fun pause(ms: Long) {
        val scaled = (ms * scale).toLong()
        if (scaled > 0) delay(scaled)
    }
}

/**
 * The debug demo's engine, picked in [com.phonelauncher.app.di.EngineModule] while the demo is on.
 * Scenarios: the big Forge pack crashes while loading; 1.12.2 on GL4ES never shows a frame
 * (so the "next graphics mode" offer can be seen); everything else plays and exits normally.
 */
@Singleton
class FakeEngine @Inject constructor(
    private val timing: FakeTiming,
    private val paths: LauncherPaths,
    @param:AppScope private val scope: CoroutineScope,
) : Engine {
    /** What each launch was asked to start, for tests. */
    val launches = mutableListOf<Pair<Instance, Account>>()

    override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
        launches += instance to account
        timing.pause(800)
        val handle = FakeGameHandle(paths.gameDir(instance.id))
        session.attach(handle)
        handle.job = scope.launch {
            val mono = { System.nanoTime() }
            val wall = { System.currentTimeMillis() }
            handle.set(GameState.Starting)
            timing.pause(1_500)
            session.event(SessionEvent.RendererInit(mono(), wall(), config.renderer))
            when {
                instance.id == CRASHING_INSTANCE_ID -> {
                    timing.pause(2_500)
                    handle.exit(ExitInfo(1, null, ExitReason.JAVA_CRASH, wall(), "Mixin apply failed"))
                }
                instance.minecraftVersion == "1.12.2" && config.renderer == RendererId.GL4ES -> {
                    handle.set(GameState.Running(null))
                }
                else -> {
                    handle.set(GameState.Running(null))
                    timing.pause(2_000)
                    val first = mono()
                    session.event(SessionEvent.FirstFrame(first, wall()))
                    handle.set(GameState.Running(first))
                    timing.pause(12_000)
                    handle.exit(ExitInfo(0, null, ExitReason.NORMAL, wall()))
                }
            }
        }
        return handle
    }

    override fun renderers(): List<RendererCapability> = RENDERERS

    private val installedMajors = java.util.concurrent.CopyOnWriteArraySet(listOf(8, 17, 21))

    override fun runtimes(): List<JavaRuntime> = installedMajors.sorted().map { JavaRuntime("jre$it", it, Abi.ARM64_V8A, "/runtimes/jre$it") }

    override fun runtimeSizeBytes(runtime: JavaRuntime): Long = RUNTIME_SIZES.getValue(runtime.majorVersion) * 3

    override fun runtimeDownloads(): List<RuntimeDownload> = RUNTIME_SIZES.map { (major, size) -> RuntimeDownload(major, size) }

    val busy = MutableStateFlow(false)
    override val runtimesBusy: StateFlow<Boolean> get() = busy

    override suspend fun installRuntime(major: Int, onProgress: (downloaded: Long, total: Long) -> Unit): JavaRuntime {
        val total = RUNTIME_SIZES.getValue(major)
        busy.value = true
        try {
            for (step in 1..10) {
                timing.pause(250)
                onProgress(total * step / 10, total)
            }
        } finally {
            busy.value = false
        }
        installedMajors += major
        return runtimes().first { it.majorVersion == major }
    }

    override suspend fun removeRuntime(major: Int): Boolean = installedMajors.remove(major)

    /** Like the real engine: the runtime used for that Java, whether or not it is downloaded. */
    override fun runtimeFor(javaMajorVersion: Int): JavaRuntime? =
        RUNTIME_SIZES.keys.firstOrNull { it >= javaMajorVersion }?.let { JavaRuntime("jre$it", it, Abi.ARM64_V8A, "/runtimes/jre$it") }

    override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit): Result<Unit> {
        onLog("Fake installer: nothing to do")
        return Result.success(Unit)
    }

    companion object {
        private val RUNTIME_SIZES = linkedMapOf(8 to 41_200_000L, 17 to 46_800_000L, 21 to 49_100_000L, 25 to 52_600_000L)
        const val CRASHING_INSTANCE_ID = "inst-forge-1201"

        val RENDERERS = listOf(
            RendererCapability(RendererId.MOBILEGLUES, "MobileGlues", "4.6", needsVulkan = false, VersionRange(min = "1.17")),
            RendererCapability(RendererId.GL4ES, "GL4ES", "2.1", needsVulkan = false, VersionRange(max = "1.16.5")),
            RendererCapability(RendererId.ZINK, "Zink", "4.6", needsVulkan = true),
            RendererCapability(RendererId.ANGLE, "ANGLE", "3.0", needsVulkan = true),
            RendererCapability(RendererId.LTW, "LTW", "4.6", needsVulkan = false, VersionRange(min = "1.17")),
            RendererCapability(RendererId.NATIVE_VULKAN, "Vulkan (built in)", null, needsVulkan = true, VersionRange(min = "26.4")),
        )
    }
}

class FakeGameHandle(override val gameDir: File) : GameHandle {
    private val stateFlow = MutableStateFlow<GameState>(GameState.Preparing)
    override val state: StateFlow<GameState> = stateFlow
    override val frames: FrameTimeSource = object : FrameTimeSource {
        override val capacity = FrameTimeSource.RING_CAPACITY
        override fun drain(out: LongArray) = 0
        override fun droppedCount() = 0L
    }
    internal var job: Job? = null

    internal fun set(s: GameState) {
        if (stateFlow.value !is GameState.Exited) stateFlow.value = s
    }

    internal fun exit(info: ExitInfo) = set(GameState.Exited(info))

    override suspend fun awaitExit(): ExitInfo = state.filterIsInstance<GameState.Exited>().first().exit

    override fun stop() {
        job?.cancel()
        exit(ExitInfo(null, null, ExitReason.USER_STOPPED, System.currentTimeMillis()))
    }
}
