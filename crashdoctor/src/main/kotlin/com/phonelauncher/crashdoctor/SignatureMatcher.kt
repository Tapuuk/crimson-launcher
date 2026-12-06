package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.SessionEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap

data class Hit(val source: Source, val lineIndex: Int, val line: String)

class MatchResult(
    val signature: Signature,
    val hits: List<Hit>,
    /** Named regex groups from every matching line, in order, without repeats. */
    val captures: Map<String, List<String>>,
    /** The first line each captured value came from, by group then value. */
    val captureLines: Map<String, Map<String, Hit>> = emptyMap(),
) {
    fun first(group: String): String? = captures[group]?.firstOrNull()
}

/** Signatures with their regexes compiled once. */
class CompiledSignatures(val file: SignatureFile) {
    val ordered: List<Signature> = file.signatures.withIndex()
        .sortedWith(compareByDescending<IndexedValue<Signature>> { it.value.priority }.thenBy { it.index })
        .map { it.value }
    val noMatch: Signature = file.signatures.first { it.id == SignatureParser.NO_MATCH }

    private val regexes = ConcurrentHashMap<String, CompiledPattern>()

    internal fun compiled(p: String): CompiledPattern = regexes.computeIfAbsent(p, ::CompiledPattern)
}

internal class CompiledPattern(source: String) {
    val pattern: java.util.regex.Pattern = java.util.regex.Pattern.compile(source)
    val groups: List<String> = GROUP_NAME.findAll(source).map { it.groupValues[1] }.toList()

    private companion object {
        val GROUP_NAME = Regex("""\(\?<([a-zA-Z][a-zA-Z0-9]*)>""")
    }
}

object SignatureMatcher {
    private const val MAX_HITS_PER_PATTERN = 20
    private const val LINES_PER_CANCEL_CHECK = 256

    /** TRIM_MEMORY_RUNNING_CRITICAL: the system will soon kill background work to keep this app alive. */
    private const val TRIM_CRITICAL = 15

    /** TRIM_MEMORY_UI_HIDDEN: the app's UI left the screen. It says nothing about memory, though it is above 15. */
    private const val TRIM_UI_HIDDEN = 20

    suspend fun match(sig: Signature, ev: SessionEvidence, compiled: CompiledSignatures): MatchResult? {
        val m = sig.match
        if (m.exit != null && !exitMatches(m.exit, ev)) return null
        val hits = ArrayList<Hit>()
        val captures = LinkedHashMap<String, LinkedHashSet<String>>()
        val lines = HashMap<String, HashMap<String, Hit>>()
        val fatalOnly = sig.turnOff
        for (p in m.all) {
            val found = find(p, ev, compiled, captures, lines, fatalOnly = fatalOnly)
            if (found.isEmpty()) return null
            hits += found
        }
        if (m.any.isNotEmpty()) {
            var held = false
            for (c in m.any) {
                val p = c.pattern
                if (p != null) {
                    val found = find(p, ev, compiled, captures, lines, fatalOnly = fatalOnly)
                    if (found.isNotEmpty()) {
                        held = true
                        hits += found
                    }
                } else if (eventHolds(c, ev)) {
                    held = true
                }
            }
            if (!held) return null
        }
        for (p in m.none) {
            if (find(p, ev, compiled, null, limit = 1).isNotEmpty()) return null
        }
        for (p in m.capture) find(p, ev, compiled, captures, lines, fatalOnly = fatalOnly)
        return MatchResult(sig, hits.distinct(), captures.mapValues { it.value.toList() }, lines)
    }

    private fun exitMatches(e: ExitMatch, ev: SessionEvidence): Boolean {
        val exit = ev.record?.exit ?: return false
        return exit.reason in e.reasons || (exit.signal != null && exit.signal in e.signals)
    }

    private suspend fun find(
        p: Pattern,
        ev: SessionEvidence,
        compiled: CompiledSignatures,
        captures: MutableMap<String, LinkedHashSet<String>>?,
        lines: MutableMap<String, HashMap<String, Hit>>? = null,
        limit: Int = MAX_HITS_PER_PATTERN,
        fatalOnly: Boolean = false,
    ): List<Hit> {
        val cp = compiled.compiled(p.regex)
        val out = ArrayList<Hit>()
        var seen = 0
        for ((src, line) in ev.lines(p.`in`)) {
            if (++seen % LINES_PER_CANCEL_CHECK == 0) currentCoroutineContext().ensureActive()
            val matcher = cp.pattern.matcher(line.value)
            if (!matcher.find()) continue
            val hit = Hit(src, line.index, line.value)
            if (fatalOnly && !ev.fatal(hit)) continue
            out += hit
            if (captures != null) {
                for (g in cp.groups) {
                    val v = runCatching { matcher.group(g) }.getOrNull()?.trim()
                    if (v.isNullOrEmpty()) continue
                    captures.getOrPut(g) { LinkedHashSet() } += v
                    lines?.getOrPut(g) { HashMap() }?.putIfAbsent(v, hit)
                }
            }
            if (out.size >= limit) break
        }
        return out
    }

    private fun eventHolds(c: Condition, ev: SessionEvidence): Boolean = when (c.event) {
        "low_memory" -> ev.lowMemoryNearExit || ev.events.any {
            it is SessionEvent.LowMemory || (it is SessionEvent.TrimMemory && isPressure(it.level, TRIM_CRITICAL))
        }
        "trim_memory" -> ev.events.any { it is SessionEvent.TrimMemory && isPressure(it.level, c.minLevel ?: TRIM_CRITICAL) }
        "heap_full" -> ev.heapFull
        "background_at_exit" -> ev.events.lastOrNull { it is SessionEvent.AppBackground || it is SessionEvent.AppForeground } is SessionEvent.AppBackground
        else -> false
    }

    internal fun isPressure(level: Int, minLevel: Int): Boolean = level != TRIM_UI_HIDDEN && level >= minLevel
}
