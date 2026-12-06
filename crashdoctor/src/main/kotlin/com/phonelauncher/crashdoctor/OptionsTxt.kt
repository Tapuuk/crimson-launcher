package com.phonelauncher.crashdoctor

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

private const val OPTIONS_TXT = "options.txt"

private fun keyOf(line: String): String? = line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim() }

/**
 * Turns a resource pack off in options.txt. The game keeps chosen packs as JSON arrays of names such as "file/X.zip";
 * the other entries keep their exact text, since the game escapes some characters its own way.
 */
internal object ResourcePackList {
    private val KEYS = listOf("resourcePacks", "incompatibleResourcePacks")
    private const val FILE_PREFIX = "file/"
    private const val PACK = "pack"
    private const val KEYS_DONE = "keys"

    suspend fun disable(gameDir: File, pack: String, io: CoroutineDispatcher): Map<String, String> = withContext(io) {
        val file = File(gameDir, OPTIONS_TXT)
        val lines = if (file.isFile) file.readLines().toMutableList() else mutableListOf()
        val undo = LinkedHashMap<String, String>()
        val done = ArrayList<String>()
        for (key in KEYS) {
            val at = lines.indexOfFirst { keyOf(it) == key }
            if (at < 0) continue
            val tokens = tokens(lines[at].substringAfter(':'))
            val i = tokens.indexOfFirst { decode(it) == FILE_PREFIX + pack }
            if (i < 0) continue
            undo["$key\tindex"] = i.toString()
            undo["$key\ttoken"] = tokens[i]
            lines[at] = "$key:" + render(tokens.filterIndexed { j, _ -> j != i })
            done += key
        }
        if (done.isEmpty()) throw FixNotApplicableException("$pack is not turned on")
        ConfigEdits.write(file, lines)
        undo[PACK] = pack
        undo[KEYS_DONE] = done.joinToString("\n")
        undo
    }

    /** Puts the pack back where it was in each list it was taken from, unless the player turned it on again. */
    suspend fun restore(gameDir: File, u: Map<String, String>, io: CoroutineDispatcher) = withContext(io) {
        val file = File(gameDir, OPTIONS_TXT)
        val lines = if (file.isFile) file.readLines().toMutableList() else mutableListOf()
        val entry = FILE_PREFIX + u.getValue(PACK)
        for (key in u[KEYS_DONE].orEmpty().split('\n').filter { it.isNotEmpty() }) {
            val token = u.getValue("$key\ttoken")
            val at = lines.indexOfFirst { keyOf(it) == key }
            if (at < 0) {
                lines += "$key:" + render(listOf(token))
                continue
            }
            val tokens = tokens(lines[at].substringAfter(':')).toMutableList()
            if (tokens.any { decode(it) == entry }) continue
            tokens.add(minOf(u.getValue("$key\tindex").toInt(), tokens.size), token)
            lines[at] = "$key:" + render(tokens)
        }
        ConfigEdits.write(file, lines)
    }

    /** The raw elements of a JSON array of strings, quotes and escapes kept. */
    fun tokens(array: String): List<String> {
        val body = array.trim().removePrefix("[").removeSuffix("]")
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var escaped = false
        for (c in body) {
            when {
                escaped -> escaped = false
                c == '\\' && quoted -> escaped = true
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> {
                    cur.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add)
                    cur.clear()
                    continue
                }
            }
            cur.append(c)
        }
        cur.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add)
        return out
    }

    private fun decode(token: String): String? = runCatching { Json.decodeFromString(String.serializer(), token) }.getOrNull()

    private fun render(tokens: List<String>) = tokens.joinToString(",", "[", "]")
}

/** Removes one option from options.txt so the game falls back to its default, and puts the old line back on undo. */
internal object OptionLines {
    private const val KEY = "key"
    private const val LINE = "line"

    suspend fun remove(gameDir: File, key: String, io: CoroutineDispatcher): Map<String, String> = withContext(io) {
        val file = File(gameDir, OPTIONS_TXT)
        val lines = if (file.isFile) file.readLines() else emptyList()
        val old = lines.firstOrNull { keyOf(it) == key } ?: throw FixNotApplicableException("$key is not set")
        ConfigEdits.write(file, lines.filterNot { keyOf(it) == key })
        mapOf(KEY to key, LINE to old)
    }

    /** The game writes every option back when it closes, so the old line replaces whatever value it wrote. */
    suspend fun restore(gameDir: File, u: Map<String, String>, io: CoroutineDispatcher) = withContext(io) {
        val file = File(gameDir, OPTIONS_TXT)
        val key = u.getValue(KEY)
        val old = u.getValue(LINE)
        val lines = if (file.isFile) file.readLines() else emptyList()
        val updated = if (lines.any { keyOf(it) == key }) lines.map { if (keyOf(it) == key) old else it } else lines + old
        ConfigEdits.write(file, updated)
    }
}
