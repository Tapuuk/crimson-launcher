package com.phonelauncher.diagnostics

import android.os.Debug
import com.phonelauncher.agent.AgentProtocol
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

class DevicePaths(override val root: File) : LauncherPaths {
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

/** Presents a frame every [frameNs] of real time, like the native ring would at a steady frame rate. */
class RealtimeFrames(private val frameNs: Long = 16_666_667L) : FrameTimeSource {
    private var next = System.nanoTime()
    val produced = AtomicLong()
    override val capacity = FrameTimeSource.RING_CAPACITY
    override fun drain(out: LongArray): Int {
        val now = System.nanoTime()
        var n = 0
        while (n < out.size && next <= now) {
            out[n++] = next
            next += frameNs
        }
        produced.addAndGet(n.toLong())
        return n
    }
    override fun droppedCount() = 0L
}

class DeviceHandle(override val frames: FrameTimeSource, override val gameDir: File) : GameHandle {
    override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
    override suspend fun awaitExit() = ExitInfo(0, null, ExitReason.NORMAL, System.currentTimeMillis())
    override fun stop() = Unit
}

/** Runs every task on [delegate] and adds up the CPU time the tasks used on their threads. */
class CpuMeteringDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    val cpuNanos = AtomicLong()
    val tasks = AtomicLong()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        delegate.dispatch(context) {
            val start = Debug.threadCpuTimeNanos()
            try {
                block.run()
            } finally {
                cpuNanos.addAndGet(Debug.threadCpuTimeNanos() - start)
                tasks.incrementAndGet()
            }
        }
    }
}

/** Stands in for the in-game agent: same protocol, sending this process's heap numbers every 500 ms. */
class FakeAgentClient(private val port: Int, private val token: String) : Thread("fake-agent") {
    @Volatile var stop = false
    val sent = AtomicLong()

    @Volatile var cpuNanos = 0L

    init {
        isDaemon = true
    }

    override fun run() {
        try {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { s ->
                val out = s.getOutputStream()
                out.write(AgentProtocol.hello(token).toByteArray())
                var gcCount = 0L
                while (!stop) {
                    val rt = Runtime.getRuntime()
                    val gc = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: gcCount++
                    val gcTime = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: 0L
                    out.write(AgentProtocol.sample(System.nanoTime(), rt.totalMemory() - rt.freeMemory(), rt.totalMemory(), rt.maxMemory(), gc, gcTime).toByteArray())
                    out.flush()
                    sent.incrementAndGet()
                    sleep(500)
                }
            }
        } catch (_: Exception) {
        } finally {
            cpuNanos = Debug.threadCpuTimeNanos()
        }
    }
}
