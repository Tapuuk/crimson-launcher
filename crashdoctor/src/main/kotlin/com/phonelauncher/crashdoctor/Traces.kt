package com.phonelauncher.crashdoctor

/** One exception in a printed Java trace: its header line and the frame lines under it. */
internal data class ExceptionBlock(val header: Int, val frames: List<Int>, val suppressed: Boolean)

/** A whole printed trace: the thrown exception first, its causes after, the root cause last. */
internal class Trace(val blocks: List<ExceptionBlock>) {
    val top: Int get() = blocks.first().header
    val end: Int get() = blocks.maxOf { it.frames.lastOrNull() ?: it.header }

    /** Root cause first, then each exception that wrapped it, out to the one that was thrown. */
    val causeFirst: List<ExceptionBlock> get() = blocks.filterNot { it.suppressed }.asReversed()
}

internal object Traces {
    private const val EXCEPTION_CLASS = """(?:[a-z_$][\w$]*\.)+[A-Z][\w$]*(?:Exception|Error|Throwable)\b(?::|\s*$)"""
    private val HEADER = Regex("""^\s*(?:Caused by: |Suppressed: |Exception in thread "[^"]+"\s+)?$EXCEPTION_CLASS""")
    private val LOGGED_HEADER = Regex("""^(?:\[[^\]]*]\s*){1,4}:?\s*(?:Exception in thread "[^"]+"\s+)?$EXCEPTION_CLASS""")
    private val FRAME = Regex("""^\s*at\s+\S""")
    private val MORE = Regex("""^\s*\.\.\. \d+ (?:more|common frames omitted)""")
    private val CAUSE = Regex("""^\s*(?:Caused by|Suppressed): """)

    fun isHeader(line: String) = HEADER.containsMatchIn(line) || LOGGED_HEADER.containsMatchIn(line)
    private fun isFrame(line: String) = FRAME.containsMatchIn(line)
    private fun isPart(line: String) = isFrame(line) || MORE.containsMatchIn(line) || CAUSE.containsMatchIn(line) && isHeader(line)

    /** The trace [index] sits in, or else the first one that starts within [window] lines after it. */
    fun at(lines: List<String>, index: Int, window: Int): Trace? {
        if (index !in lines.indices) return null
        var top = -1
        if (isHeader(lines[index]) || isPart(lines[index])) {
            var i = index
            while (i >= 0) {
                val line = lines[i]
                if (isHeader(line) && !CAUSE.containsMatchIn(line)) {
                    top = i
                    break
                }
                if (!isPart(line)) break
                i--
            }
        }
        if (top < 0) {
            val end = minOf(lines.size, index + window)
            top = (index until end).firstOrNull { isHeader(lines[it]) && !CAUSE.containsMatchIn(lines[it]) } ?: return null
        }
        return read(lines, top)
    }

    /** Index of every line that starts a trace. */
    fun tops(lines: List<String>): List<Int> = lines.indices.filter { isHeader(lines[it]) && !CAUSE.containsMatchIn(lines[it]) && it + 1 < lines.size && isFrame(lines[it + 1]) }

    private fun read(lines: List<String>, top: Int): Trace {
        val blocks = ArrayList<ExceptionBlock>()
        var header = top
        var suppressed = false
        var frames = ArrayList<Int>()
        var i = top + 1
        while (i < lines.size) {
            val line = lines[i]
            when {
                isFrame(line) -> frames += i
                MORE.containsMatchIn(line) -> Unit
                CAUSE.containsMatchIn(line) && isHeader(line) -> {
                    blocks += ExceptionBlock(header, frames, suppressed)
                    header = i
                    suppressed = line.trimStart().startsWith("Suppressed:")
                    frames = ArrayList()
                }
                else -> break
            }
            i++
        }
        blocks += ExceptionBlock(header, frames, suppressed)
        return Trace(blocks)
    }
}
