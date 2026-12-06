package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/** One line of events.jsonl. Times are CLOCK_MONOTONIC ns (same clock as frames.bin) plus wall time. */
@Serializable
sealed interface SessionEvent {
    val monoNanos: Long
    val wallEpochMs: Long

    @Serializable @SerialName("renderer_init")
    data class RendererInit(override val monoNanos: Long, override val wallEpochMs: Long, val renderer: RendererId, val glVersion: String? = null) : SessionEvent

    @Serializable @SerialName("first_frame")
    data class FirstFrame(override val monoNanos: Long, override val wallEpochMs: Long) : SessionEvent

    @Serializable @SerialName("trim_memory")
    data class TrimMemory(override val monoNanos: Long, override val wallEpochMs: Long, val level: Int) : SessionEvent

    @Serializable @SerialName("low_memory")
    data class LowMemory(override val monoNanos: Long, override val wallEpochMs: Long, val availMemBytes: Long) : SessionEvent

    @Serializable @SerialName("thermal_status")
    data class ThermalStatus(override val monoNanos: Long, override val wallEpochMs: Long, val status: Int) : SessionEvent

    @Serializable @SerialName("app_background")
    data class AppBackground(override val monoNanos: Long, override val wallEpochMs: Long) : SessionEvent

    @Serializable @SerialName("app_foreground")
    data class AppForeground(override val monoNanos: Long, override val wallEpochMs: Long) : SessionEvent

    @Serializable @SerialName("fix_applied")
    data class FixApplied(override val monoNanos: Long, override val wallEpochMs: Long, val fixRecordId: String, val fix: Fix) : SessionEvent

    @Serializable @SerialName("log")
    data class Note(override val monoNanos: Long, override val wallEpochMs: Long, val tag: String, val message: String) : SessionEvent
}

interface DiagnosticsSession {
    val dir: File

    /** Extra JVM args the engine must add: the -javaagent for heap/GC stats and the -Xlog:gc file. */
    val jvmArgs: List<String>

    /** Called by the engine once the game process exists; starts draining frames and sampling. */
    fun attach(handle: GameHandle)

    fun event(e: SessionEvent)
    fun close(exit: ExitInfo)

    /** Returns once the folder is complete on disk. The engine awaits this before the game process exits. */
    suspend fun awaitClosed() {}

    /** Frame stats for the in-game overlay, refreshed on every frame drain. */
    val live: StateFlow<LiveFrameStats> get() = LiveFrameStats.NONE
}

/** [recentFrameMs] holds the latest frame times, oldest first, at most [LiveFrameStats.WINDOW]. */
class LiveFrameStats(
    val fps: Float,
    val recentFrameMs: FloatArray,
    /** The game's Java heap; -1 while unknown. */
    val heapUsedBytes: Long = -1,
    val heapMaxBytes: Long = -1,
) {
    companion object {
        const val WINDOW = 120
        val NONE: StateFlow<LiveFrameStats> = MutableStateFlow(LiveFrameStats(0f, FloatArray(0)))
    }
}

@Serializable
data class SessionStart(
    val instance: Instance,
    val device: DeviceProfile,
    val config: LaunchConfig,
    val mods: List<InstalledMod>,
    val appVersion: String,
    /** Java major the game ran on; filled by the engine once the runtime is picked. */
    val runtimeMajor: Int? = null,
    /** Record game time as it was when the session started; the session's play time counts only if it was on. */
    val recordGameTime: Boolean = true,
)

@Serializable
data class SessionStats(
    val durationMs: Long,
    val frameCount: Long,
    val avgFps: Double,
    val medianFrameMs: Double,
    val low1PctFps: Double,
    val low01PctFps: Double,
    val stutterCount: Int,
    val longestFrameMs: Double,
    val throttledMs: Long,
    val peakHeapBytes: Long?,
)

@Serializable
data class SessionSummary(
    val instanceId: String,
    val dirPath: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val exit: ExitInfo?,
    val renderer: RendererId,
    val stats: SessionStats?,
    val recordGameTime: Boolean = true,
)

/** One perf.csv row; null where the phone doesn't expose the value. */
@Serializable
data class PerfSample(
    val monoNanos: Long,
    val rssKb: Long?,
    val pssKb: Long?,
    val availMemBytes: Long?,
    val lowMemory: Boolean?,
    val heapUsedBytes: Long?,
    val heapCommittedBytes: Long?,
    val heapMaxBytes: Long?,
    val gcCount: Long?,
    val gcTimeMs: Long?,
    val threadCount: Int?,
    val processCpuPct: Double?,
    val cpuFreqKhz: List<Long?>,
    val batteryPct: Int?,
    val batteryTempC: Double?,
    val charging: Boolean?,
    val thermalStatus: Int?,
    val thermalHeadroom: Double?,
    val gpuBusyPct: Double?,
)

/** What a shared session is cleaned of: [secrets] maps each account value to its label, and [redact] cleans a text file. */
class ShareRedaction(val secrets: Map<String, String>, val redact: (String) -> String)

interface SessionStore {
    fun sessions(instanceId: String): Flow<List<SessionSummary>>
    suspend fun frames(sessionDir: File): LongArray
    suspend fun perf(sessionDir: File): List<PerfSample>
    suspend fun events(sessionDir: File): List<SessionEvent>
    suspend fun stats(sessionDir: File): SessionStats

    /**
     * Zips the folder into the share cache with [redaction] applied, and returns the zip; the UI hands it to the share sheet.
     * A session that never closed cleanly was never scrubbed, so nothing in the folder is trusted to be clean.
     */
    suspend fun zipForShare(sessionDir: File, redaction: ShareRedaction): File

    /** Keeps the newest [maxSessions] and stays under [maxBytes]; returns deleted folders. */
    suspend fun applyRetention(maxSessions: Int, maxBytes: Long): List<File>
}

interface DiagnosticsRecorder {
    fun start(start: SessionStart): DiagnosticsSession
}
