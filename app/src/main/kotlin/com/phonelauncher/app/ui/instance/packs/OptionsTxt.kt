package com.phonelauncher.app.ui.instance.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import com.phonelauncher.engine.launch.GameDefaults
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** How a Minecraft version keeps its enabled resource packs in `options.txt`, checked against Mojang's client jars. */
enum class PackOptions {
    /** 1.6 and older: a single pack as `skin:Pack.zip`, or `skin:Default` for none. */
    SKIN,

    /** 13w36a to 1.12.2: `resourcePacks:["Pack.zip"]`. */
    BARE,

    /** 17w43a (1.13) and later: `resourcePacks:["vanilla","file/Pack.zip"]`. */
    FILE;

    companion object {
        private val RESOURCE_PACKS_FROM = Instant.parse("2013-09-05T13:05:40Z") // 13w36a
        private val FILE_IDS_FROM = Instant.parse("2017-10-25T14:43:50Z") // 17w43a

        /**
         * From the version's `releaseTime`, so snapshots and pre-releases land on the right side; the release number
         * is the fallback. 1.6.4 came out after 13w36a but still reads `skin:`.
         */
        fun of(mcVersion: String, releaseTime: String?): PackOptions {
            val v = mcVersion.trim()
            if (v == "1.6" || v.startsWith("1.6.")) return SKIN
            val time = releaseTime?.let {
                try {
                    OffsetDateTime.parse(it).toInstant()
                } catch (_: DateTimeParseException) {
                    null
                }
            }
            if (time != null) return when {
                time < RESOURCE_PACKS_FROM -> SKIN
                time < FILE_IDS_FROM -> BARE
                else -> FILE
            }
            val release = PackFormat.release(v) ?: return FILE
            return when {
                release.first <= 6 -> SKIN
                release.first < 13 -> BARE
                else -> FILE
            }
        }
    }
}

/**
 * Minecraft's `options.txt` keeps the enabled resource packs as `resourcePacks:["vanilla","file/Pack.zip"]`, lowest
 * priority first; see [PackOptions] for older versions. Changes follow the game's pack screen: enabling a pack adds it
 * on top, and one the game may call incompatible also goes into `incompatibleResourcePacks`, or the game drops it at
 * start. Without a `resourcePacks` line the game enables vanilla alone, so the first pack enabled writes the line.
 * The game reads the last line of a key, so that is the one read, and a write leaves one line.
 */
object OptionsTxt {
    private const val OPTIONS = "options.txt"
    private const val PACKS = "resourcePacks"
    private const val INCOMPATIBLE = "incompatibleResourcePacks"
    private const val SKIN = "skin"
    private const val NO_SKIN = "Default"
    private const val FILE = "file/"

    /** The enabled resource pack file names, highest priority first; empty when none are listed. */
    fun enabledPacks(text: String, style: PackOptions = PackOptions.FILE): List<String> =
        if (style == PackOptions.SKIN) listOfNotNull(value(text, SKIN)?.takeIf { it.isNotEmpty() && it != NO_SKIN })
        else list(text, PACKS).orEmpty().map(::fileNameOf).reversed()

    fun enabledPacks(gameDir: File, style: PackOptions = PackOptions.FILE): List<String> =
        GameDefaults.current(gameDir, OPTIONS)?.readText()?.let { enabledPacks(it, style) }.orEmpty()

    fun setResourcePack(
        text: String,
        fileName: String,
        enabled: Boolean,
        incompatible: Boolean = false,
        style: PackOptions = PackOptions.FILE,
    ): String {
        if (style == PackOptions.SKIN) return when {
            enabled -> text.putLine(SKIN, fileName)
            value(text, SKIN) == fileName -> text.putLine(SKIN, NO_SKIN)
            else -> text
        }
        val packs = list(text, PACKS)
        val bad = list(text, INCOMPATIBLE)
        val entry = if (style == PackOptions.BARE) fileName else FILE + fileName
        val nextPacks = when {
            !enabled -> packs?.filterNot { it.names(fileName) }
            packs == null -> (if (style == PackOptions.BARE) emptyList() else listOf("vanilla")) + entry
            packs.any { it.names(fileName) } -> packs
            else -> packs + entry
        }
        val listed = nextPacks?.firstOrNull { it.names(fileName) }
        val nextBad = when {
            !enabled -> bad?.filterNot { it.names(fileName) }
            !incompatible || listed == null || bad.orEmpty().any { it.names(fileName) } -> bad
            else -> bad.orEmpty() + listed
        }
        return text.put(PACKS, packs, nextPacks).put(INCOMPATIBLE, bad, nextBad)
    }

    /**
     * Swaps [fileName] with the next pack above it ([up]) or below it, among the [present] pack files, so built-in
     * packs like vanilla keep their place. Unchanged when there is nothing to swap with.
     */
    fun move(text: String, fileName: String, up: Boolean, present: Set<String>): String {
        val packs = list(text, PACKS) ?: return text
        val at = packs.indexOfFirst { it.names(fileName) }.takeIf { it >= 0 } ?: return text
        val steps = if (up) (at + 1 until packs.size) else (at - 1 downTo 0)
        val other = steps.firstOrNull { i -> fileNameOf(packs[i]) in present } ?: return text
        val next = packs.toMutableList().apply { this[at] = packs[other]; this[other] = packs[at] }
        return text.put(PACKS, packs, next)
    }

    /**
     * Applies [change] to `options.txt` in [gameDir]; a missing file starts from the modpack's defaults (see
     * [GameDefaults]), else with just that line. The new text goes to a file beside it that then replaces it, so a
     * failed write leaves the old file whole.
     */
    fun update(gameDir: File, change: (String) -> String) = update(gameDir, change) { f, text -> f.writeText(text) }

    internal fun update(gameDir: File, change: (String) -> String, write: (File, String) -> Unit) {
        val f = File(gameDir, OPTIONS)
        val before = GameDefaults.current(gameDir, OPTIONS)?.readText() ?: ""
        val after = change(before)
        if (after == before) return
        gameDir.mkdirs()
        val tmp = File(gameDir, "options.txt.tmp")
        try {
            write(tmp, after)
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    private fun String.names(fileName: String) = this == FILE + fileName || this == fileName

    /** Versions before 1.13 list pack files by bare name, so other bare entries (vanilla, mods' packs) pass too; callers match files. */
    private fun fileNameOf(entry: String): String = entry.removePrefix(FILE)

    private fun value(text: String, key: String): String? =
        text.lineSequence().map { it.removeSuffix("\r") }.lastOrNull { it.startsWith("$key:") }?.substringAfter(':')

    private fun list(text: String, key: String): List<String>? = value(text, key)?.let(::parse)

    /** [text] with [key]'s list set to [next]; nothing changes when [next] is [before]. */
    private fun String.put(key: String, before: List<String>?, next: List<String>?): String =
        if (next == null || next == before) this else putLine(key, toJson(next))

    /** [text] with one `key:value` line, where the first one was, or at the end. */
    private fun String.putLine(key: String, value: String): String {
        val line = "$key:$value"
        if (lineSequence().none { it.startsWith("$key:") }) {
            val eol = if (contains("\r\n")) "\r\n" else "\n"
            return if (isEmpty() || endsWith("\n")) "$this$line$eol" else "$this$eol$line$eol"
        }
        var written = false
        return split('\n').mapNotNull { raw ->
            val l = raw.removeSuffix("\r")
            when {
                !l.startsWith("$key:") -> raw
                written -> null
                else -> line + raw.removePrefix(l).also { written = true }
            }
        }.joinToString("\n")
    }

    /**
     * Points the pack lists, or 1.6's `skin:`, at [to] where they name [from], keeping its place in the order and the
     * `file/` prefix as the game wrote it.
     */
    fun renameResourcePack(text: String, from: String, to: String): String {
        fun renamed(key: String, t: String): String {
            val before = list(t, key) ?: return t
            return t.put(key, before, before.map { if (it.names(from)) it.removeSuffix(from) + to else it }.distinct())
        }
        val lists = renamed(INCOMPATIBLE, renamed(PACKS, text))
        return if (value(lists, SKIN) == from) lists.putLine(SKIN, to) else lists
    }

    /** Applies [renameResourcePack] to `options.txt` in [gameDir], if it exists. */
    fun rename(gameDir: File, from: String, to: String) {
        if (GameDefaults.current(gameDir, OPTIONS) != null) update(gameDir) { renameResourcePack(it, from, to) }
    }

    private fun parse(value: String): List<String>? = try {
        (Json.parseToJsonElement(value) as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun toJson(list: List<String>) = JsonArray(list.map(::JsonPrimitive)).toString()
}
