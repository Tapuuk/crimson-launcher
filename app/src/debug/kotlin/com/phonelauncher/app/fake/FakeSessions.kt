package com.phonelauncher.app.fake

import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.ShareRedaction
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Synthetic session data: a loading gap, steady frames, a warm-up throttle, GC hitches and a few stutters. */
object FakeSessionData {
    const val T0 = 5_000_000_000_000L
    private const val LOADING_NS = 18_000_000_000L

    fun frames(seed: String, durationMs: Long, crashedEarly: Boolean): LongArray {
        if (crashedEarly) return LongArray(0)
        val r = Random(seed.hashCode())
        val end = T0 + durationMs * 1_000_000L
        val out = ArrayList<Long>(((durationMs / 16) + 16).toInt())
        var t = T0 + LOADING_NS
        while (t < end) {
            out += t
            val progress = (t - T0).toDouble() / (end - T0)
            val base = if (progress > 0.6) 21.5 else 16.7
            var ms = base + r.nextDouble(-1.2, 1.8) + sin(progress * 40) * 0.6
            val roll = r.nextDouble()
            if (roll < 0.004) ms += r.nextDouble(30.0, 110.0)
            else if (roll < 0.02) ms += r.nextDouble(6.0, 18.0)
            t += (ms * 1_000_000).toLong()
        }
        return out.toLongArray()
    }

    fun perf(seed: String, durationMs: Long): List<PerfSample> {
        val r = Random(seed.hashCode() + 1)
        val maxHeap = 2_944L * 1024 * 1024
        var heap = 600L * 1024 * 1024
        var gc = 0L
        return (0 until durationMs step 500).map { ms ->
            val progress = ms.toDouble() / durationMs
            heap += r.nextLong(8, 28) * 1024 * 1024
            if (heap > maxHeap * 0.78) {
                heap = (maxHeap * 0.35).toLong() + r.nextLong(0, 200) * 1024 * 1024
                gc++
            }
            val thermal = when {
                progress > 0.85 -> 2
                progress > 0.55 -> 1
                else -> 0
            }
            val freq = when (thermal) {
                0 -> 2_910_000L
                1 -> 2_400_000L
                else -> 1_900_000L
            }
            PerfSample(
                monoNanos = T0 + ms * 1_000_000L,
                rssKb = (heap / 1024) + 900_000, pssKb = (heap / 1024) + 850_000,
                availMemBytes = 2_400L * 1024 * 1024 - heap / 3, lowMemory = false,
                heapUsedBytes = heap, heapCommittedBytes = maxHeap * 8 / 10, heapMaxBytes = maxHeap,
                gcCount = gc, gcTimeMs = gc * 35, threadCount = 64 + (ms / 30_000).toInt(), processCpuPct = 140.0 + r.nextDouble(-20.0, 30.0),
                cpuFreqKhz = listOf(1_700_000L, 1_700_000L, freq - 500_000, freq),
                batteryPct = (88 - ms / 60_000).toInt(), batteryTempC = 31.0 + progress * 9, charging = false,
                thermalStatus = thermal, thermalHeadroom = 0.4 + progress * 0.6, gpuBusyPct = null,
            )
        }
    }

    fun events(durationMs: Long, renderer: RendererId, crashedEarly: Boolean): List<SessionEvent> {
        val wall = FakeData.NOW
        fun at(ms: Long) = T0 + ms * 1_000_000L
        return buildList {
            add(SessionEvent.RendererInit(at(2_000), wall, renderer, "3.2"))
            if (crashedEarly) return@buildList
            add(SessionEvent.FirstFrame(LOADING_NS + T0, wall))
            add(SessionEvent.ThermalStatus(at((durationMs * 0.55).toLong()), wall, 1))
            add(SessionEvent.TrimMemory(at((durationMs * 0.7).toLong()), wall, 15))
            add(SessionEvent.AppBackground(at((durationMs * 0.75).toLong()), wall))
            add(SessionEvent.AppForeground(at((durationMs * 0.77).toLong()), wall))
            add(SessionEvent.ThermalStatus(at((durationMs * 0.85).toLong()), wall, 2))
        }
    }

    fun stats(frames: LongArray, perf: List<PerfSample>, durationMs: Long): SessionStats {
        if (frames.size < 2) return SessionStats(durationMs, frames.size.toLong(), 0.0, 0.0, 0.0, 0.0, 0, 0.0, 0, perf.mapNotNull { it.heapUsedBytes }.maxOrNull())
        val deltas = DoubleArray(frames.size - 1) { (frames[it + 1] - frames[it]) / 1_000_000.0 }
        val sorted = deltas.sortedArray()
        val median = sorted[sorted.size / 2]
        fun lowFps(pct: Double): Double {
            val worst = sorted.takeLast(max(1, (sorted.size * pct).toInt()))
            return 1000.0 / worst.average()
        }
        val window = 120
        var stutters = 0
        for (i in deltas.indices) {
            val from = max(0, i - window)
            val local = if (i - from < 10) median else deltas.copyOfRange(from, i).sortedArray().let { it[it.size / 2] }
            if (deltas[i] > 2 * local) stutters++
        }
        val spanS = (frames.last() - frames.first()) / 1e9
        val throttled = perf.zipWithNext().filter { (a, _) -> (a.thermalStatus ?: 0) >= 2 }.sumOf { (a, b) -> (b.monoNanos - a.monoNanos) / 1_000_000 }
        return SessionStats(
            durationMs = durationMs,
            frameCount = frames.size.toLong(),
            avgFps = (frames.size - 1) / spanS,
            medianFrameMs = median,
            low1PctFps = lowFps(0.01),
            low01PctFps = lowFps(0.001),
            stutterCount = stutters,
            longestFrameMs = sorted.last(),
            throttledMs = throttled,
            peakHeapBytes = perf.mapNotNull { it.heapUsedBytes }.maxOrNull(),
        )
    }
}

@Singleton
class FakeSessionStore @Inject constructor(
    private val paths: LauncherPaths,
    @param:ShareDir private val shareDir: File,
) : SessionStore {
    private data class Record(val summary: SessionSummary, val durationMs: Long)

    private val records = MutableStateFlow<List<Record>>(seed())
    private val statsCache = HashMap<String, SessionStats>()

    private fun dirFor(instanceId: String, startedAt: Long): String =
        paths.sessionsDir(instanceId).resolve(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAt))).path

    private fun seed(): List<Record> {
        val day = 86_400_000L
        fun rec(instanceId: String, ago: Long, minutes: Long, renderer: RendererId, reason: ExitReason): Record {
            val start = FakeData.NOW - ago
            val dur = minutes * 60_000
            val exit = ExitInfo(if (reason == ExitReason.NORMAL) 0 else 1, null, reason, start + dur)
            return Record(SessionSummary(instanceId, dirFor(instanceId, start), start, start + dur, exit, renderer, null), dur)
        }
        return listOf(
            rec(FakeData.FABRIC_ID, day / 3, 14, RendererId.MOBILEGLUES, ExitReason.NORMAL),
            rec(FakeData.FABRIC_ID, day + 3_600_000, 9, RendererId.MOBILEGLUES, ExitReason.NORMAL),
            rec(FakeData.FABRIC_ID, 3 * day, 2, RendererId.GL4ES, ExitReason.NATIVE_CRASH),
            rec(FakeData.FORGE_PACK_ID, 2 * day, 1, RendererId.MOBILEGLUES, ExitReason.JAVA_CRASH),
            rec(FakeData.FORGE_PACK_ID, 4 * day, 22, RendererId.MOBILEGLUES, ExitReason.NORMAL),
        )
    }

    private fun record(dir: File) = records.value.firstOrNull { it.summary.dirPath == dir.path }
    private fun crashedEarly(r: Record?) = r != null && r.durationMs < 90_000 && r.summary.exit?.reason != ExitReason.NORMAL
    private fun durationOf(dir: File) = record(dir)?.durationMs ?: 600_000L

    override fun sessions(instanceId: String): Flow<List<SessionSummary>> = records.map { list ->
        list.filter { it.summary.instanceId == instanceId }
            .sortedByDescending { it.summary.startedAtEpochMs }
            .map { it.summary.copy(stats = statsFor(File(it.summary.dirPath))) }
    }

    private fun statsFor(dir: File): SessionStats = synchronized(statsCache) {
        statsCache.getOrPut(dir.path) { FakeSessionData.stats(framesSync(dir), FakeSessionData.perf(dir.name, durationOf(dir)), durationOf(dir)) }
    }

    private fun framesSync(dir: File) = FakeSessionData.frames(dir.path, durationOf(dir), crashedEarly(record(dir)))

    override suspend fun frames(sessionDir: File): LongArray = framesSync(sessionDir)
    override suspend fun perf(sessionDir: File): List<PerfSample> = FakeSessionData.perf(sessionDir.name, durationOf(sessionDir))
    override suspend fun events(sessionDir: File): List<SessionEvent> {
        val r = record(sessionDir)
        return FakeSessionData.events(durationOf(sessionDir), r?.summary?.renderer ?: RendererId.MOBILEGLUES, crashedEarly(r))
    }

    override suspend fun stats(sessionDir: File): SessionStats = statsFor(sessionDir)

    override suspend fun zipForShare(sessionDir: File, redaction: ShareRedaction): File {
        shareDir.mkdirs()
        val zip = shareDir.resolve("session-${sessionDir.name}.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("session.json"))
            val r = record(sessionDir)
            out.write("""{"instanceId":"${r?.summary?.instanceId}","renderer":"${r?.summary?.renderer}","fake":true}""".toByteArray())
            out.closeEntry()
        }
        return zip
    }

    override suspend fun applyRetention(maxSessions: Int, maxBytes: Long): List<File> {
        val sorted = records.value.sortedByDescending { it.summary.startedAtEpochMs }
        val drop = sorted.drop(maxSessions)
        records.update { it - drop.toSet() }
        return drop.map { File(it.summary.dirPath) }
    }

    fun add(summary: SessionSummary, durationMs: Long) {
        records.update { it + Record(summary, durationMs) }
    }
}

@Singleton
class FakeDiagnosticsRecorder @Inject constructor(
    private val paths: LauncherPaths,
    private val store: FakeSessionStore,
) : DiagnosticsRecorder {
    override fun start(start: SessionStart): DiagnosticsSession {
        val startedAt = System.currentTimeMillis()
        val dir = paths.sessionsDir(start.instance.id).resolve(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAt)))
        return FakeDiagnosticsSession(dir, start, startedAt, store)
    }
}

class FakeDiagnosticsSession(
    override val dir: File,
    private val start: SessionStart,
    private val startedAt: Long,
    private val store: FakeSessionStore,
) : DiagnosticsSession {
    val events = mutableListOf<SessionEvent>()
    var closedWith: ExitInfo? = null
        private set

    override val jvmArgs: List<String> = listOf("-javaagent:agent.jar", "-Xlog:gc*:file=${dir.path}/gc.log:uptime,level,tags")

    override fun attach(handle: GameHandle) = Unit

    override fun event(e: SessionEvent) {
        events += e
    }

    override fun close(exit: ExitInfo) {
        if (closedWith != null) return
        closedWith = exit
        val playedMs = max(exit.endedAtEpochMs - startedAt, 1_000L)
        // Fake launches last seconds; stretch them so the session viewer has a real-looking graph.
        store.add(SessionSummary(start.instance.id, dir.path, startedAt, exit.endedAtEpochMs, exit, start.config.renderer, null, start.recordGameTime), playedMs * 40)
    }
}
