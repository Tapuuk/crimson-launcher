package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.GameLogText
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.diagnostics.PerfCsv
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.diagnostics.SessionRecord
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile

/** What a session folder says about how the game ended, read with size caps. */
class SessionEvidence(
    val dir: File,
    val record: SessionRecord?,
    val lines: Map<Source, List<String>>,
    val events: List<SessionEvent>,
    val lowMemoryNearExit: Boolean,
    /** The game's GC log shows the heap full ([HeapPressure]). */
    val heapFull: Boolean = false,
) {
    fun lines(sources: List<Source>): Sequence<Pair<Source, IndexedValue<String>>> =
        sources.asSequence().flatMap { src -> lines[src].orEmpty().withIndex().asSequence().map { src to it } }

    /** Which game log lines were logged as errors; see [LogLevels.severe]. */
    val severeLog: BooleanArray by lazy { LogLevels.severe(lines[Source.LOG].orEmpty()) }

    /** Crash report text, native crash dumps, and game log lines logged as errors: what a crash leaves behind. */
    fun fatal(hit: Hit): Boolean = when (hit.source) {
        Source.CRASH, Source.NATIVE -> true
        Source.LOG -> severeLog.getOrElse(hit.lineIndex) { true }
        Source.LOGCAT -> FATAL_LOGCAT.containsMatchIn(hit.line)
        else -> false
    }

    /** Where the last trace the game log shows as an error starts. */
    val lastLogError: Int? by lazy {
        val log = lines[Source.LOG].orEmpty()
        Traces.tops(log).lastOrNull { severeLog.getOrElse(it) { true } }
    }

    /**
     * The error the game stopped on: a crash report, the last trace the game log shows as an error, or an error line
     * with no such trace after it. A trace a mod caught and logged earlier is not it.
     */
    fun stoppedOn(hit: Hit): Boolean = when (hit.source) {
        Source.CRASH -> true
        Source.LOG -> {
            val last = lastLogError
            val trace = Traces.at(lines[Source.LOG].orEmpty(), hit.lineIndex, TRACE_WINDOW)
            if (trace != null) trace.top == last else last == null || last < hit.lineIndex
        }
        else -> false
    }

    /** [stoppedOn], and the game log ends soon after it: the process did not go on running for long. */
    fun endedOn(hit: Hit): Boolean {
        if (!stoppedOn(hit)) return false
        if (hit.source != Source.LOG) return true
        val log = lines[Source.LOG].orEmpty()
        val end = Traces.at(log, hit.lineIndex, TRACE_WINDOW)?.end ?: hit.lineIndex
        return log.size - 1 - end <= TAIL_LINES
    }

    /** The frames of the main thread in the last thread dump the launcher took from the game, top frame first; empty when it took none. */
    val mainThreadFrames: List<String> by lazy {
        val out = SessionReader.readLines(File(dir, SessionFiles.GAME_OUTPUT))
        val start = out.indexOfLast { it.startsWith(THREAD_DUMP_MARK) }
        if (start < 0) return@lazy emptyList()
        val main = out.drop(start + 1).dropWhile { !it.startsWith("\"main\"") }.drop(1)
        main.takeWhile { it.startsWith("    at ") }
    }

    private companion object {
        /** A logcat line logged at the fatal level, as native crash dumps are: "11-22 17:15:51.658 19120 19120 F DEBUG   : ...". */
        val FATAL_LOGCAT = Regex("""^\S+\s+\S+\s+\d+\s+\d+\s+F\s""")
        const val THREAD_DUMP_MARK = "PhoneLauncher: thread dump"
        const val TRACE_WINDOW = 80
        /** Lines a game logs between a fatal error and its exit, such as stopping the sound engine. */
        const val TAIL_LINES = 40
    }
}

object SessionReader {
    /** Loader errors sit near the top of a log, the crash itself near the end; the middle is skipped. */
    const val HEAD_BYTES = 512 * 1024
    const val TAIL_BYTES = 2 * 1024 * 1024
    const val MAX_LINE_CHARS = 2_000
    const val MAX_CRASH_REPORTS = 3
    const val EVENTS_TAIL_BYTES = 512 * 1024
    const val PERF_TAIL_BYTES = 64 * 1024
    const val GC_TAIL_BYTES = 256 * 1024

    /** session.json holds every mod with its compat verdict; big modpacks stay well under this. */
    const val SESSION_JSON_MAX_BYTES = 16 * 1024 * 1024

    /** perf.csv rows are 500 ms apart; this many before the end count as "near exit". */
    private const val PERF_ROWS_NEAR_EXIT = 60

    private val json = Json { ignoreUnknownKeys = true }
    private val eventJson = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    fun read(dir: File): SessionEvidence {
        val record = File(dir, SessionFiles.SESSION_JSON).takeIf { it.isFile && it.length() <= SESSION_JSON_MAX_BYTES }?.let { f ->
            runCatching { json.decodeFromString(SessionRecord.serializer(), f.readText()) }.getOrNull()
        }
        val crashReports = File(dir, SessionFiles.CRASH_REPORTS).listFiles { f -> f.isFile }
            .orEmpty().sortedByDescending { it.lastModified() }.take(MAX_CRASH_REPORTS)
        val native = listOf(File(dir, SessionFiles.NATIVE_CRASH_TXT)) +
            dir.listFiles { f -> f.isFile && f.name.startsWith("hs_err") }.orEmpty().sortedBy { it.name }
        val lines = mapOf(
            Source.LOG to gameLog(dir),
            Source.CRASH to crashReports.flatMap { readLines(it) },
            Source.LOGCAT to readLines(File(dir, SessionFiles.LOGCAT_TXT)),
            Source.NATIVE to native.flatMap { readLines(it) },
            Source.EXIT to listOfNotNull(record?.exit?.message).flatMap { it.lines() }.map(::clip),
        )
        return SessionEvidence(dir, record, lines, readEvents(File(dir, SessionFiles.EVENTS_JSONL)), lowMemoryNearExit(File(dir, SessionFiles.PERF_CSV)), HeapPressure.isFull(readLines(File(dir, SessionFiles.GC_LOG), head = 0, tail = GC_TAIL_BYTES)))
    }

    /**
     * The game's file log, or its console output when the file log is missing (the game died before
     * log4j opened it). The console holds log4j XML events under Mojang's log configs, so it is unwrapped.
     */
    private fun gameLog(dir: File): List<String> {
        readLines(File(dir, SessionFiles.LATEST_LOG)).takeIf { lines -> lines.any { it.isNotBlank() } }?.let { return it }
        return GameLogText.plainLines(readLines(File(dir, SessionFiles.GAME_OUTPUT)).asSequence()).map(::clip).toList()
    }

    /**
     * At most [HEAD_BYTES] + [TAIL_BYTES] of the file, split into lines no longer than [MAX_LINE_CHARS].
     * The head keeps its cut-off last line; the tail drops its first line only when the cut lands inside it.
     */
    fun readLines(file: File, head: Int = HEAD_BYTES, tail: Int = TAIL_BYTES): List<String> {
        if (!file.isFile) return emptyList()
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                if (len <= head.toLong() + tail) {
                    split(readRange(raf, 0, len.toInt()))
                } else {
                    val top = split(readRange(raf, 0, head)).let { if (it.lastOrNull() == "") it.dropLast(1) else it }
                    val bottom = split(readRange(raf, len - tail, tail)).let { if (startsMidLine(raf, len - tail)) it.drop(1) else it }
                    top + "[crash doctor skipped ${len - head - tail} bytes]" + bottom
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun startsMidLine(raf: RandomAccessFile, offset: Long): Boolean {
        if (offset <= 0) return false
        raf.seek(offset - 1)
        return raf.read() != '\n'.code
    }

    private fun readRange(raf: RandomAccessFile, from: Long, size: Int): String {
        val buf = ByteArray(size)
        raf.seek(from)
        raf.readFully(buf)
        return String(buf, Charsets.UTF_8)
    }

    private fun split(text: String): List<String> = text.lineSequence().map(::clip).toList()

    private fun clip(line: String): String = if (line.length > MAX_LINE_CHARS) line.substring(0, MAX_LINE_CHARS) else line

    private fun readEvents(file: File): List<SessionEvent> {
        if (!file.isFile) return emptyList()
        val lines = readLines(file, head = 0, tail = EVENTS_TAIL_BYTES)
        return lines.filter { it.isNotBlank() }.mapNotNull { runCatching { eventJson.decodeFromString(SessionEvent.serializer(), it) }.getOrNull() }
    }

    private fun lowMemoryNearExit(file: File): Boolean {
        val col = PerfCsv.COLUMNS.indexOf("low_memory")
        if (col < 0 || !file.isFile) return false
        return readLines(file, head = 0, tail = PERF_TAIL_BYTES)
            .filter { it.isNotBlank() && !it.startsWith(PerfCsv.COLUMNS.first()) }
            .takeLast(PERF_ROWS_NEAR_EXIT)
            .any { it.split(',').getOrNull(col) == "true" }
    }
}
