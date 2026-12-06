package com.phonelauncher.app.ui.logs

import com.phonelauncher.core.model.GameLogText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.Reader
import java.util.zip.GZIPInputStream

enum class LogLevel { UNKNOWN, TRACE, DEBUG, INFO, WARN, ERROR, FATAL }

class LogLine(val text: String, val level: LogLevel)

/** Longer lines are cut here, so one runaway line (a dumped buffer, a minified JSON) can't run the app out of memory. */
const val MAX_LINE_CHARS = 16 * 1024

private fun cut(line: String) = if (line.length <= MAX_LINE_CHARS) line else line.substring(0, MAX_LINE_CHARS) + "…"

/** Lines of at most [MAX_LINE_CHARS], marked with "…" when cut; the rest of a longer line is skipped without being kept. */
internal fun Reader.cappedLines(): Sequence<String> = sequence {
    val line = StringBuilder()
    var cutShort = false
    val buf = CharArray(8 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        for (i in 0 until n) {
            val c = buf[i]
            if (c == '\n') {
                yield(line.removeSuffix("\r").toString() + if (cutShort) "…" else "")
                line.setLength(0)
                cutShort = false
            } else if (line.length < MAX_LINE_CHARS) {
                line.append(c)
            } else {
                cutShort = true
            }
        }
    }
    if (line.isNotEmpty() || cutShort) yield(line.toString() + if (cutShort) "…" else "")
}

/** Where a tagged line's timestamp and thread end, and where its level word sits, both as character offsets. */
class LogTags(val prefixEnd: Int, val level: IntRange)

object LogLevels {
    /** `[12:34:56] [Render thread/WARN]:`, Forge's `[18Nov2026 12:34:56.789] [main/INFO] [x/]:`, and old `2013-07-01 12:00:00 [INFO]`. */
    private val TAGGED = Regex(
        """^(?:\d{4}-\d{2}-\d{2} [\d:.,]+ )?(?:\[[^\]]*] ?)*?\[(?:[^\]]*/)?(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|SEVERE|FATAL)]""",
    )
    private val JUL = Regex("""^(WARNING|SEVERE|INFO):""")
    private val CONTINUATION = Regex("""^(?:\s|Caused by: |Suppressed: |\.\.\. \d+ more)""")
    private val THROWABLE = Regex("""^(?:Exception in thread |[\w$]+(?:\.[\w$]+)+(?:Exception|Error|Throwable)\b)""")

    fun tags(line: String): LogTags? = TAGGED.find(line)?.let { LogTags(it.range.last + 1, it.groups[1]!!.range) }

    /** A line without its own level that continues a stack trace or a multi-line message takes the one before it. */
    fun detect(line: String, previous: LogLevel): LogLevel {
        TAGGED.find(line)?.let { return parse(it.groupValues[1]) }
        JUL.find(line)?.let { return parse(it.groupValues[1]) }
        if (THROWABLE.containsMatchIn(line)) return if (previous >= LogLevel.WARN) previous else LogLevel.ERROR
        if (line.isBlank() || CONTINUATION.containsMatchIn(line)) return previous
        return LogLevel.UNKNOWN
    }

    fun lines(texts: Iterable<String>, previous: LogLevel = LogLevel.UNKNOWN): List<LogLine> {
        var level = previous
        return texts.map { t -> LogLine(t, detect(t, level).also { level = it }) }
    }

    private fun parse(s: String) = when (s) {
        "TRACE" -> LogLevel.TRACE
        "DEBUG" -> LogLevel.DEBUG
        "INFO" -> LogLevel.INFO
        "WARN", "WARNING" -> LogLevel.WARN
        "ERROR", "SEVERE" -> LogLevel.ERROR
        else -> LogLevel.FATAL
    }
}

data class LogMatch(val line: Int, val start: Int, val end: Int)

object LogSearch {
    const val MAX_MATCHES = 10_000

    fun find(lines: List<LogLine>, query: String): List<LogMatch> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<LogMatch>()
        for ((i, line) in lines.withIndex()) {
            var from = 0
            while (true) {
                val at = line.text.indexOf(query, from, ignoreCase = true)
                if (at < 0) break
                out += LogMatch(i, at, at + query.length)
                if (out.size >= MAX_MATCHES) return out
                from = at + query.length
            }
        }
        return out
    }
}

/**
 * Reads what was added to a log file since the last [read], as whole lines, at most [MAX_BATCH_BYTES] a call.
 * Mojang's log4j XML events are turned into plain lines once their closing tag arrives. A file that got shorter was replaced, so it is read
 * again from the start and the batch says [Batch.reset].
 */
class LogTail(private val file: File) {
    class Batch(val lines: List<String>, val reset: Boolean)

    private var offset = 0L
    private val partial = ByteArrayOutputStream()
    private val event = StringBuilder()

    fun read(flushPartial: Boolean = false): Batch {
        val length = file.length()
        var reset = false
        if (length < offset) {
            offset = 0
            partial.reset()
            event.setLength(0)
            reset = true
        }
        val out = ArrayList<String>()
        var eof = true
        if (length > offset) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(64 * 1024)
                var budget = MAX_BATCH_BYTES
                while (budget > 0) {
                    val n = raf.read(buf)
                    if (n <= 0) break
                    budget -= n
                    offset += n
                    var start = 0
                    for (i in 0 until n) {
                        if (buf[i] != '\n'.code.toByte()) continue
                        keep(buf, start, i)
                        line(cut(partial.toString(Charsets.UTF_8.name()).removeSuffix("\r")), out)
                        partial.reset()
                        start = i + 1
                    }
                    keep(buf, start, n)
                }
                eof = budget > 0
            }
        }
        if (flushPartial && eof) {
            if (partial.size() > 0) {
                line(cut(partial.toString(Charsets.UTF_8.name()).removeSuffix("\r")), out)
                partial.reset()
            }
            if (event.isNotEmpty()) {
                out += GameLogText.plain(event.toString()).removeSuffix("\n").lines().map(::cut)
                event.setLength(0)
            }
        }
        return Batch(out, reset)
    }

    /** Holds at most a line's worth of bytes; [cut] marks the line when more arrived. */
    private fun keep(buf: ByteArray, from: Int, to: Int) {
        val room = MAX_LINE_BYTES - partial.size()
        if (room <= 0) return
        partial.write(buf, from, minOf(to - from, room))
    }

    private fun line(text: String, out: MutableList<String>) {
        if (event.isEmpty() && !GameLogText.hasEvents(text)) {
            out += text
            return
        }
        event.append(text).append('\n')
        val done = text.contains(CLOSE) && event.lastIndexOf(OPEN) < event.lastIndexOf(CLOSE)
        if (done || event.length > MAX_EVENT_CHARS) {
            out += GameLogText.plain(event.toString()).removeSuffix("\n").lines().map(::cut)
            event.setLength(0)
        }
    }

    private companion object {
        const val OPEN = "<log4j:Event"
        const val CLOSE = "</log4j:Event>"
        const val MAX_EVENT_CHARS = 1024 * 1024
        const val MAX_BATCH_BYTES = 4 * 1024 * 1024

        /** Up to 4 bytes a character, plus one so a cut line still decodes longer than [MAX_LINE_CHARS] and gets its mark. */
        const val MAX_LINE_BYTES = MAX_LINE_CHARS * 4 + 1
    }
}

class LogBuffer(private val maxLines: Int = MAX_LINES) {
    private val lines = ArrayDeque<LogLine>()
    private var level = LogLevel.UNKNOWN

    fun add(texts: List<String>) {
        for (t in texts) {
            level = LogLevels.detect(t, level)
            lines.addLast(LogLine(t, level))
            if (lines.size > maxLines) lines.removeFirst()
        }
    }

    fun clear() {
        lines.clear()
        level = LogLevel.UNKNOWN
    }

    fun snapshot(): List<LogLine> = lines.toList()

    companion object {
        const val MAX_LINES = 100_000
    }
}

object LogFiles {
    val FOLDERS = listOf("logs", "crash-reports")
    const val LATEST = "logs/latest.log"

    data class Entry(val path: String, val name: String, val bytes: Long, val modifiedEpochMs: Long)

    /** Files in the instance's logs/ and crash-reports/, newest first. [Entry.path] is relative to the game folder. */
    fun list(gameDir: File): List<Entry> = FOLDERS.flatMap { folder ->
        File(gameDir, folder).listFiles()?.filter { it.isFile }.orEmpty().map { Entry("$folder/${it.name}", it.name, it.length(), it.lastModified()) }
    }.sortedWith(compareByDescending<Entry> { it.modifiedEpochMs }.thenBy { it.name })

    /** The file at [path] when it sits directly in one of [FOLDERS], else null. */
    fun resolve(gameDir: File, path: String): File? {
        val file = File(gameDir, path).canonicalFile
        val parent = file.parentFile ?: return null
        return file.takeIf { FOLDERS.any { File(gameDir, it).canonicalFile == parent } }
    }

    /** Unpacked size read at most; a `.gz` can hold far more than the phone has memory or patience for. */
    const val MAX_READ_BYTES = 64L * 1024 * 1024

    /** Whole text lines of a log, unpacking `.gz` and log4j XML; keeps the newest [maxLines] of the first [MAX_READ_BYTES]. */
    suspend fun read(file: File, maxLines: Int = LogBuffer.MAX_LINES): List<LogLine> {
        val buffer = LogBuffer(maxLines)
        val context = currentCoroutineContext()
        file.inputStream().use { raw ->
            val input = if (file.name.endsWith(".gz", ignoreCase = true)) GZIPInputStream(raw) else raw
            Capped(input, MAX_READ_BYTES).bufferedReader(Charsets.UTF_8).use { r ->
                for (chunk in GameLogText.plainLines(r.cappedLines()).map(::cut).chunked(1024)) {
                    context.ensureActive()
                    buffer.add(chunk)
                }
            }
        }
        return buffer.snapshot()
    }

    private class Capped(input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(): Int {
            if (left <= 0) return -1
            return super.read().also { if (it >= 0) left-- }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            return super.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }

    fun shareName(name: String): String =
        name.removeSuffix(".gz").replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "log" }.let { if ('.' in it) it else "$it.log" }
}
