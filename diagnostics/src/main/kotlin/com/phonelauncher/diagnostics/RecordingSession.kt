package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.LiveFrameStats
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * One recording. All file work runs in a single coroutine on the injected IO dispatcher:
 * frames drained every 250 ms, a perf row every 500 ms, buffers written out every 2 s.
 * [event], [attach] and [close] only hand data to that coroutine and never block.
 *
 * Nothing is recorded until [attach]. A session that is never attached waits for the `:game` process to take the
 * folder over (it rewrites the recording marker with its own pid), then follows frames.bin for [live] and, on
 * [close], writes the launcher's exit into the record the game left, or finishes the folder itself when the game
 * died before closing its own session.
 */
class RecordingSession internal constructor(
    override val dir: File,
    override val jvmArgs: List<String>,
    private var record: SessionRecord,
    private val env: SessionEnvironment,
    private val registry: SessionRegistry,
    private var agent: AgentServer?,
    dispatcher: CoroutineDispatcher,
    private val gameDir: File? = null,
    private var agentHandoff: AgentHandoff? = null,
) : DiagnosticsSession {
    private val clock = env.clock
    private val events = Channel<SessionEvent>(Channel.UNLIMITED)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val closeRequest = AtomicReference<ExitInfo?>(null)

    @Volatile
    private var handle: GameHandle? = null

    private val drainBuf = LongArray(DRAIN_BATCH)
    private val rowBuf = StringBuilder(256)
    private var frames: FramesWriter? = null
    private var perfOut: BufferedWriter? = null
    private var eventsOut: BufferedWriter? = null
    private var probe: PerfProbe? = null
    private var signals: AutoCloseable? = null
    private var firstFrameSeen = false
    private var lastLowMemory = false
    private val liveFrames = LiveFrameTracker()
    private var takenOver = false
    private var followOffset = FramesWriter.HEADER_BYTES.toLong()
    private var followBuf: ByteBuffer? = null
    private var handoffTries = 0

    override val live: StateFlow<LiveFrameStats> = liveFrames.state

    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("diagnostics-${dir.name}"))
    private val job: Job = scope.launch { run() }

    override fun attach(handle: GameHandle) {
        this.handle = handle
        wake.trySend(Unit)
    }

    override fun event(e: SessionEvent) {
        events.trySend(e)
    }

    override fun close(exit: ExitInfo) {
        if (closeRequest.compareAndSet(null, exit)) wake.trySend(Unit)
    }

    override suspend fun awaitClosed() = job.join()

    private suspend fun run() {
        try {
            while (handle == null) {
                val exit = closeRequest.get()
                if (exit != null) {
                    finishUnattached(exit)
                    return
                }
                followGame()
                withTimeoutOrNull(FrameTimeSource.DRAIN_INTERVAL_MS) { wake.receive() }
            }
            open()
            var tick = 0L
            while (true) {
                val exit = closeRequest.get()
                step(sample = tick % PERF_EVERY_TICKS == 0L)
                if (exit != null) {
                    finish(exit)
                    return
                }
                if (tick % FLUSH_EVERY_TICKS == FLUSH_EVERY_TICKS - 1) flush()
                tick++
                withTimeoutOrNull(FrameTimeSource.DRAIN_INTERVAL_MS) { wake.receive() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { note("recorder", "Recording stopped early: ${t.javaClass.simpleName}: ${t.message}") }
        } finally {
            release()
            File(dir, SessionFiles.RECORDING_MARKER).delete()
            registry.ended(record.instanceId, dir)
        }
    }

    private fun open() {
        File(dir, SessionFiles.AGENT_HANDOFF).delete()
        frames = FramesWriter(File(dir, SessionFiles.FRAMES_BIN))
        perfOut = writer(SessionFiles.PERF_CSV).apply {
            write(PerfCsv.HEADER)
            write('\n'.code)
            flush()
        }
        eventsOut = writer(SessionFiles.EVENTS_JSONL)
        signals = runCatching { env.watchSignals(::event) }.getOrNull()
    }

    private fun writer(name: String) =
        BufferedWriter(OutputStreamWriter(FileOutputStream(File(dir, name)), Charsets.UTF_8), WRITE_BUFFER)

    private fun step(sample: Boolean) {
        val h = handle
        if (h != null) {
            drainFrames(h.frames)
            frames?.flush()
            liveFrames.publish(clock.monoNanos())
            if (probe == null) probe = runCatching { env.openProbe() }.getOrNull()
        }
        bindHandedOffAgent()
        agent?.poll()
        if (sample && h != null) samplePerf()
        writeEvents()
    }

    private fun drainFrames(source: FrameTimeSource) {
        val out = frames ?: return
        while (true) {
            val n = source.drain(drainBuf)
            if (n <= 0) return
            if (!firstFrameSeen) {
                firstFrameSeen = true
                val now = clock.monoNanos()
                writeEvent(SessionEvent.FirstFrame(drainBuf[0], clock.wallMs() - (now - drainBuf[0]) / 1_000_000))
            }
            out.append(drainBuf, n)
            liveFrames.add(drainBuf, n)
        }
    }

    private fun samplePerf() {
        val p = probe ?: return
        val now = clock.monoNanos()
        val raw = runCatching { p.sample(now) }.getOrNull() ?: return
        val s = withAgent(raw)
        val used = s.heapUsedBytes
        val max = s.heapMaxBytes
        if (used != null && max != null) handle?.frames?.publishHeap(used, max)
        rowBuf.setLength(0)
        PerfCsv.appendRow(rowBuf, s)
        rowBuf.append('\n')
        perfOut?.append(rowBuf)
        val low = s.lowMemory == true
        if (low && !lastLowMemory) writeEvent(SessionEvent.LowMemory(now, clock.wallMs(), s.availMemBytes ?: -1))
        lastLowMemory = low
    }

    private fun withAgent(s: PerfSample): PerfSample {
        val a = agent?.latest
        if (a == null || !a.valid) return s
        return s.copy(
            heapUsedBytes = a.heapUsed.orNull(),
            heapCommittedBytes = a.heapCommitted.orNull(),
            heapMaxBytes = a.heapMax.orNull(),
            gcCount = a.gcCount.orNull(),
            gcTimeMs = a.gcTimeMs.orNull(),
        )
    }

    private fun Long.orNull(): Long? = if (this >= 0) this else null

    private fun writeEvents() {
        while (true) {
            val e = events.tryReceive().getOrNull() ?: return
            if (e is SessionEvent.FirstFrame) {
                if (firstFrameSeen) continue
                firstFrameSeen = true
            }
            writeEvent(e)
        }
    }

    private fun writeEvent(e: SessionEvent) {
        val out = eventsOut ?: return
        out.write(DiagnosticsJson.encodeEvent(e))
        out.write('\n'.code)
    }

    private fun note(tag: String, message: String) =
        writeEvent(SessionEvent.Note(clock.monoNanos(), clock.wallMs(), tag, message))

    private fun flush() {
        frames?.flush()
        perfOut?.flush()
        eventsOut?.flush()
    }

    private fun finish(exit: ExitInfo) {
        val h = handle
        if (h != null) {
            drainFrames(h.frames)
            agent?.poll()
            samplePerf()
        }
        signals?.let { runCatching { it.close() } }
        signals = null
        writeEvents()
        flush()
        if (h != null) copyGameLogs(h.gameDir)
        runCatching { env.dumpLogcat(File(dir, SessionFiles.LOGCAT_TXT)) }
        record = record.copy(
            endedAtEpochMs = exit.endedAtEpochMs,
            exit = exit,
            framesRecorded = frames?.frameCount ?: 0,
            framesDropped = h?.let { runCatching { it.frames.droppedCount() }.getOrNull() },
            agentConnected = agent?.everConnected == true,
        )
        DiagnosticsJson.writeRecord(dir, record)
    }

    private fun copyGameLogs(gameDir: File) {
        runCatching {
            val latest = File(gameDir, "logs/latest.log")
            if (latest.isFile) latest.copyTo(File(dir, SessionFiles.LATEST_LOG), overwrite = true)
        }
        runCatching {
            val reports = File(gameDir, "crash-reports")
            val since = record.startedAtEpochMs - CRASH_REPORT_SLACK_MS
            val fresh = reports.listFiles()?.filter { it.isFile && it.lastModified() >= since }.orEmpty()
            if (fresh.isNotEmpty()) {
                val target = File(dir, SessionFiles.CRASH_REPORTS).apply { mkdirs() }
                fresh.forEach { it.copyTo(File(target, it.name), overwrite = true) }
            }
        }
    }

    /** The launcher-side session lets go of the port once it sees the takeover, so binding may take a few tries. */
    private fun bindHandedOffAgent() {
        val h = agentHandoff ?: return
        if (agent == null) agent = runCatching { AgentServer(h.token, port = h.port) }.getOrNull()
        if (agent != null || ++handoffTries >= HANDOFF_TRIES) agentHandoff = null
    }

    private fun followGame() {
        agent?.poll()
        if (!takenOver && gameTookOver()) {
            takenOver = true
            agent?.close()
            agent = null
        }
        if (takenOver) {
            runCatching { followFrames() }
            liveFrames.publish(clock.monoNanos())
        }
    }

    /** The `:game` process rewrote the marker with its pid, or already finished and removed it. */
    private fun gameTookOver(): Boolean = markerPid() != env.myPid()

    private fun markerPid(): Int? =
        runCatching { File(dir, SessionFiles.RECORDING_MARKER).readText().trim().toInt() }.getOrNull()

    /** Feeds [liveFrames] with the frames the game's recorder appended to frames.bin since the last call. */
    private fun followFrames() {
        val file = File(dir, SessionFiles.FRAMES_BIN)
        val length = file.length()
        if (length < followOffset) followOffset = FramesWriter.HEADER_BYTES.toLong()
        val n = ((length - followOffset) / 8).toInt().coerceAtMost(DRAIN_BATCH)
        if (n <= 0) return
        val buf = followBuf ?: ByteBuffer.allocate(DRAIN_BATCH * 8).order(ByteOrder.LITTLE_ENDIAN).also { followBuf = it }
        buf.clear()
        buf.limit(n * 8)
        RandomAccessFile(file, "r").use { raf ->
            val ch = raf.channel
            var pos = followOffset
            while (buf.hasRemaining()) {
                val read = ch.read(buf, pos)
                if (read <= 0) break
                pos += read
            }
        }
        val got = buf.position() / 8
        buf.flip()
        for (i in 0 until got) drainBuf[i] = buf.getLong()
        followOffset += got * 8L
        liveFrames.add(drainBuf, got)
    }

    private suspend fun finishUnattached(exit: ExitInfo) {
        agent?.poll()
        val launcherAgentConnected = agent?.everConnected == true
        val tookOver = takenOver || gameTookOver()
        agent?.close()
        agent = null
        if (tookOver) awaitGameRecorder()
        val game = if (tookOver) DiagnosticsJson.readRecord(dir) else null
        val gameClosed = game?.exit != null
        if (!gameClosed) {
            if (tookOver) gameDir?.let(::copyGameLogs)
            runCatching { env.dumpLogcat(File(dir, SessionFiles.LOGCAT_TXT)) }
        }
        appendEvents()
        val base = game ?: record
        record = if (gameClosed) {
            base.copy(endedAtEpochMs = exit.endedAtEpochMs, exit = exit)
        } else {
            base.copy(
                endedAtEpochMs = exit.endedAtEpochMs,
                exit = exit,
                framesRecorded = framesOnDisk(),
                agentConnected = base.agentConnected || launcherAgentConnected,
            )
        }
        DiagnosticsJson.writeRecord(dir, record)
        // The store may have cached stats from the game's record, whose end time was the game's own.
        File(dir, SessionFiles.STATS_CACHE_JSON).delete()
    }

    /** Waits while a live `:game` recorder still holds the folder, which happens only if it is slow to close. */
    private suspend fun awaitGameRecorder() {
        repeat((GAME_CLOSE_WAIT_MS / GAME_CLOSE_POLL_MS).toInt()) {
            val pid = markerPid() ?: return
            if (pid == env.myPid() || !env.isAlive(pid)) return
            delay(GAME_CLOSE_POLL_MS)
        }
    }

    /** Appends the launcher's own events after the game's, starting a new line if the game's last one was cut off. */
    private fun appendEvents() {
        val file = File(dir, SessionFiles.EVENTS_JSONL)
        val cutOff = file.length() > 0 && RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
        BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8), WRITE_BUFFER).use { out ->
            if (cutOff) out.write('\n'.code)
            eventsOut = out
            writeEvents()
            out.flush()
        }
        eventsOut = null
    }

    private fun framesOnDisk(): Long {
        val length = File(dir, SessionFiles.FRAMES_BIN).length()
        return if (length > FramesWriter.HEADER_BYTES) (length - FramesWriter.HEADER_BYTES) / 8 else 0
    }

    private fun release() {
        events.close()
        signals?.let { runCatching { it.close() } }
        probe?.let { runCatching { it.close() } }
        frames?.let { runCatching { it.close() } }
        perfOut?.let { runCatching { it.close() } }
        eventsOut?.let { runCatching { it.close() } }
        agent?.close()
        File(dir, SessionFiles.AGENT_HANDOFF).delete()
    }

    internal companion object {
        const val DRAIN_BATCH = 8192
        const val WRITE_BUFFER = 16 * 1024
        const val PERF_EVERY_TICKS = 2L
        const val FLUSH_EVERY_TICKS = 8L
        const val HANDOFF_TRIES = 40
        const val GAME_CLOSE_WAIT_MS = 3_000L
        const val GAME_CLOSE_POLL_MS = 100L

        /**
         * Only crash reports written during this session are copied, with slack for file time rounding. It stays
         * under the gap between a crash and the retry after it, or the retry would carry the last attempt's report.
         */
        const val CRASH_REPORT_SLACK_MS = 1_000L
    }
}
