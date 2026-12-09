package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.core.model.ShareRedaction
import com.phonelauncher.engine.exit.SessionScrubber
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads session folders. The recorder runs in the :game process and this store usually in the UI
 * process, so a session counts as live while its `recording` marker names a running process of this app.
 * A session with no exit and no live recorder ended abnormally; its end is worked out from the last
 * frame or perf row and written back to session.json.
 */
@Singleton
class FileSessionStore internal constructor(
    private val paths: LauncherPaths,
    private val registry: SessionRegistry,
    private val host: StoreEnvironment,
    private val io: CoroutineDispatcher,
    private val livePollMs: Long = LIVE_POLL_MS,
) : SessionStore {

    @Inject
    constructor(
        paths: LauncherPaths,
        registry: SessionRegistry,
        host: StoreEnvironment,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(paths, registry, host, io, LIVE_POLL_MS)

    override fun sessions(instanceId: String): Flow<List<SessionSummary>> = channelFlow {
        paths.ensureCreated()
        val instanceDir = paths.sessionsDir(instanceId).apply { mkdirs() }
        val refresh = Channel<Unit>(Channel.CONFLATED)
        refresh.trySend(Unit)
        launch { registry.changes.filter { it == instanceId }.collect { refresh.trySend(Unit) } }
        val dirWatch = host.watch(listOf(instanceDir)) { _, _ -> refresh.trySend(Unit) }
        var liveWatch: AutoCloseable? = null
        var livePoll: Job? = null
        try {
            for (unused in refresh) {
                livePoll?.cancel()
                livePoll = null
                val list = listSessions(instanceId)
                send(list)
                liveWatch?.close()
                val live = list.filter { it.endedAtEpochMs == null }.map { File(it.dirPath) }
                liveWatch = host.watch(live) { _, name ->
                    if (name == SessionFiles.RECORDING_MARKER || name == SessionFiles.SESSION_JSON) refresh.trySend(Unit)
                }
                if (live.any { !isLive(it) }) {
                    refresh.trySend(Unit)
                } else if (live.isNotEmpty()) {
                    livePoll = launch {
                        while (true) {
                            delay(livePollMs)
                            if (live.any { !isLive(it) }) {
                                refresh.trySend(Unit)
                                return@launch
                            }
                        }
                    }
                }
            }
        } finally {
            livePoll?.cancel()
            liveWatch?.close()
            dirWatch.close()
        }
    }.flowOn(io)

    private fun listSessions(instanceId: String): List<SessionSummary> {
        val dirs = paths.sessionsDir(instanceId).listFiles()?.filter(SessionFiles::isSessionDir).orEmpty()
        return dirs.mapNotNull { dir ->
            val record = DiagnosticsJson.readRecord(dir)?.let { reconcile(dir, it) } ?: return@mapNotNull null
            SessionSummary(
                instanceId = record.instanceId,
                dirPath = dir.absolutePath,
                startedAtEpochMs = record.startedAtEpochMs,
                endedAtEpochMs = record.endedAtEpochMs,
                exit = record.exit,
                renderer = record.start.config.renderer,
                stats = if (record.exit == null) null else runCatching { statsBlocking(dir, record) }.getOrNull(),
                recordGameTime = record.start.recordGameTime,
            )
        }.sortedByDescending { it.startedAtEpochMs }
    }

    fun isLive(dir: File): Boolean {
        if (registry.isActive(dir)) return true
        val pid = runCatching { File(dir, SessionFiles.RECORDING_MARKER).readText().trim().toInt() }.getOrNull() ?: return false
        return host.isOurProcess(pid)
    }

    /** Fills in the end of a session whose recorder died without closing it. */
    private fun reconcile(dir: File, record: SessionRecord): SessionRecord {
        if (record.exit != null || isLive(dir)) return record
        val lastMono = SessionStatsCalculator.lastMono(
            runCatching { readFrames(File(dir, SessionFiles.FRAMES_BIN)) }.getOrDefault(LongArray(0)),
            readPerf(dir),
        )
        val endedAt = record.startedAtEpochMs +
            if (lastMono != null) maxOf(0L, (lastMono - record.startedAtMonoNanos) / 1_000_000) else 0L
        val nativeCrash = File(dir, SessionFiles.NATIVE_CRASH_TXT).isFile
        val ended = record.copy(
            endedAtEpochMs = endedAt,
            exit = ExitInfo(
                exitCode = null,
                signal = null,
                reason = if (nativeCrash) ExitReason.NATIVE_CRASH else ExitReason.KILLED_BY_SYSTEM,
                endedAtEpochMs = endedAt,
                message = "The game process stopped without closing the session.",
            ),
            endInferred = true,
        )
        runCatching {
            DiagnosticsJson.writeRecord(dir, ended)
            File(dir, SessionFiles.RECORDING_MARKER).delete()
        }
        runCatching { statsBlocking(dir, ended) }
        return ended
    }

    override suspend fun frames(sessionDir: File): LongArray = withContext(io) {
        readFrames(File(sessionDir, SessionFiles.FRAMES_BIN))
    }

    override suspend fun perf(sessionDir: File): List<PerfSample> = withContext(io) { readPerf(sessionDir) }

    override suspend fun events(sessionDir: File): List<SessionEvent> = withContext(io) { readEvents(sessionDir) }

    override suspend fun stats(sessionDir: File): SessionStats = withContext(io) {
        statsBlocking(sessionDir, DiagnosticsJson.readRecord(sessionDir)?.let { reconcile(sessionDir, it) })
    }

    private fun readPerf(dir: File): List<PerfSample> {
        val f = File(dir, SessionFiles.PERF_CSV)
        return if (f.isFile) PerfCsv.parse(f.readText()) else emptyList()
    }

    private fun readEvents(dir: File): List<SessionEvent> {
        val f = File(dir, SessionFiles.EVENTS_JSONL)
        return if (f.isFile) DiagnosticsJson.decodeEvents(f.readText()) else emptyList()
    }

    /** Ended sessions keep their stats in stats.json so the list doesn't re-read every frames.bin. */
    private fun statsBlocking(dir: File, record: SessionRecord?): SessionStats {
        val cache = File(dir, SessionFiles.STATS_CACHE_JSON)
        val ended = record?.exit != null
        if (ended && cache.isFile) {
            runCatching { DiagnosticsJson.pretty.decodeFromString(CachedStats.serializer(), cache.readText()) }
                .getOrNull()
                ?.takeIf { it.version == STATS_VERSION }
                ?.let { return it.stats }
        }
        val duration = record?.endedAtEpochMs?.let { it - record.startedAtEpochMs }
        val stats = SessionStatsCalculator.compute(
            frames = readFrames(File(dir, SessionFiles.FRAMES_BIN)),
            perf = readPerf(dir),
            events = readEvents(dir),
            durationMs = duration,
            endMonoNanos = if (record != null && duration != null) record.startedAtMonoNanos + duration * 1_000_000 else null,
        )
        if (ended) {
            runCatching {
                DiagnosticsJson.writeAtomically(cache, DiagnosticsJson.pretty.encodeToString(CachedStats.serializer(), CachedStats(STATS_VERSION, stats)))
            }
        }
        return stats
    }

    override suspend fun zipForShare(sessionDir: File, redaction: ShareRedaction): File = withContext(io) {
        paths.ensureCreated()
        val shareDir = File(paths.cacheDir, SHARE_DIR).apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - SHARE_MAX_AGE_MS
        shareDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }

        val instanceId = sessionDir.parentFile?.name ?: "session"
        val zip = File(shareDir, "$instanceId-${sessionDir.name}.zip")
        val tmp = File(shareDir, zip.name + ".tmp")
        val skip = setOf(SessionFiles.STATS_CACHE_JSON, SessionFiles.RECORDING_MARKER, SessionFiles.AGENT_HANDOFF)
        val scrubber = SessionScrubber(redaction.secrets)
        ZipOutputStream(FileOutputStream(tmp).buffered()).use { out ->
            sessionDir.walkTopDown().filter { it.isFile && it.name !in skip && !it.name.endsWith(".tmp") }.forEach { f ->
                val text = scrubber.sharesAsText(f)
                if (!text && !scrubber.sharesAsIs(f)) return@forEach
                out.putNextEntry(ZipEntry("${sessionDir.name}/${f.relativeTo(sessionDir).invariantSeparatorsPath}"))
                if (text) out.write(redaction.redact(f.readText(Charsets.UTF_8)).toByteArray(Charsets.UTF_8))
                else f.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        zip.delete()
        check(tmp.renameTo(zip)) { "Could not write ${zip.name}" }
        zip
    }

    /**
     * Newest sessions are kept while both limits hold; the first one that breaks either limit and every
     * older one are deleted. Live sessions and the newest finished one count toward the limits first and are
     * never deleted, so a crash can still be shared right after it happens however big its logs are.
     */
    override suspend fun applyRetention(maxSessions: Int, maxBytes: Long): List<File> = withContext(io) {
        paths.ensureCreated()
        val all = paths.sessionsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
            .flatMap { inst -> inst.listFiles()?.filter(SessionFiles::isSessionDir).orEmpty() }
            .map { dir -> Triple(dir, startTime(dir), dirSize(dir)) }
            .sortedByDescending { it.second }

        val (live, ended) = all.partition { isLive(it.first) }
        val kept = live + ended.take(1)
        val finished = ended.drop(1)
        var keptCount = kept.size
        var keptBytes = kept.sumOf { it.third }
        var overLimit = false
        val deleted = ArrayList<File>()
        for ((dir, _, size) in finished) {
            if (!overLimit && keptCount < maxSessions && keptBytes + size <= maxBytes) {
                keptCount++
                keptBytes += size
            } else {
                overLimit = true
                if (!isLive(dir) && dir.deleteRecursively()) deleted += dir
            }
        }
        deleted.mapNotNull { it.parentFile?.name }.distinct().forEach(registry::changed)
        deleted
    }

    private fun startTime(dir: File): Long =
        DiagnosticsJson.readRecord(dir)?.startedAtEpochMs ?: dir.lastModified()

    private fun dirSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private companion object {
        const val STATS_VERSION = 2
        const val SHARE_DIR = "share"
        const val SHARE_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val LIVE_POLL_MS = 2_000L
    }
}
