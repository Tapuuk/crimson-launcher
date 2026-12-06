package com.phonelauncher.app.ui.instance.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.IOException
import com.phonelauncher.app.ui.instance.packs.PackFiles.readAtMost
import java.util.zip.ZipFile

/** The game versions a pack says it was made for, as `pack.mcmeta` declares them. */
data class PackFormats(
    val packFormat: Int? = null,
    /** `supported_formats`, read by 1.20.2 and later. */
    val supported: IntRange? = null,
    /** `min_format` and `max_format`, read by 1.21.9 and later; minor versions are ignored. */
    val minMax: IntRange? = null,
) {
    /** The formats a game with resource pack format [game] accepts this pack in; null when the pack doesn't say. */
    fun rangeFor(game: Int): IntRange? {
        val point = packFormat?.let { it..it }
        return when {
            game >= MIN_MAX_FROM -> minMax ?: supported ?: point
            game >= SUPPORTED_FROM -> supported ?: point
            else -> point
        }
    }

    /** False when the game would call the pack incompatible; null when that can't be told. */
    fun fits(game: Int): Boolean? = rangeFor(game)?.let { game in it }

    private companion object {
        const val SUPPORTED_FROM = 18
        const val MIN_MAX_FROM = 65
    }
}

/** Resource pack formats: what a pack declares, and what a Minecraft version reads. */
object PackFormat {
    private const val MAX_VERSION_JSON_BYTES = 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(mcmeta: String): PackFormats? {
        val pack = try {
            (json.parseToJsonElement(mcmeta.removePrefix("\uFEFF")) as? JsonObject)?.get("pack") as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return PackFormats(
            packFormat = (pack["pack_format"] as? JsonPrimitive)?.intOrNull,
            supported = pack["supported_formats"]?.let(::range),
            minMax = major(pack["min_format"])?.let { min -> major(pack["max_format"])?.let { max -> min..max } },
        ).takeIf { it.packFormat != null || it.supported != null || it.minMax != null }
    }

    private fun range(e: JsonElement): IntRange? = when (e) {
        is JsonPrimitive -> e.intOrNull?.let { it..it }
        is JsonArray -> e.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.takeIf { it.size == 2 }?.let { (a, b) -> a..b }
        is JsonObject -> major(e["min_inclusive"])?.let { a -> major(e["max_inclusive"])?.let { b -> a..b } }
        else -> null
    }

    /** `69`, or `[69, 0]` for a major and minor version. */
    private fun major(e: JsonElement?): Int? = when (e) {
        is JsonPrimitive -> e.intOrNull
        is JsonArray -> (e.firstOrNull() as? JsonPrimitive)?.intOrNull
        else -> null
    }

    /**
     * The resource pack format the game reads: from `version.json` inside its client jar when that is there,
     * otherwise from the table of released versions. Null for versions it doesn't know.
     */
    fun ofGame(clientJar: File, mcVersion: String): Int? = fromJar(clientJar) ?: known(mcVersion)

    private fun fromJar(jar: File): Int? {
        if (!jar.isFile) return null
        return try {
            ZipFile(jar).use { zip ->
                zip.getEntry("version.json")?.let { e -> zip.getInputStream(e).use { fromVersionJson(String(it.readAtMost(MAX_VERSION_JSON_BYTES))) } }
            }
        } catch (_: IOException) {
            null
        } catch (_: PackFiles.TooLarge) {
            null
        }
    }

    /** `pack_version` is a number up to 1.19.x, then `{"resource": n}`, then `{"resource_major": n}` from 1.21.9. */
    fun fromVersionJson(text: String): Int? {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return when (val v = root["pack_version"]) {
            is JsonPrimitive -> v.intOrNull
            is JsonObject -> major(v["resource_major"]) ?: major(v["resource"])
            else -> null
        }
    }

    fun known(mcVersion: String): Int? {
        val v = release(mcVersion) ?: return null
        if (v > LAST_KNOWN) return null
        return TABLE.lastOrNull { (from, _) -> from <= v }?.second
    }

    /** `1.21.4` as `21 to 4`; null for snapshots and anything that isn't a 1.x release. */
    fun release(mcVersion: String): Pair<Int, Int>? {
        val m = RELEASE.matchEntire(mcVersion.trim()) ?: return null
        return m.groupValues[1].toInt() to (m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0)
    }

    private val RELEASE = Regex("""1\.(\d+)(?:\.(\d+))?""")

    private operator fun Pair<Int, Int>.compareTo(o: Pair<Int, Int>) = compareValuesBy(this, o, { it.first }, { it.second })

    private val LAST_KNOWN = 21 to 10

    private val TABLE = listOf(
        (6 to 0) to 1, (9 to 0) to 2, (11 to 0) to 3, (13 to 0) to 4, (15 to 0) to 5, (16 to 2) to 6, (17 to 0) to 7,
        (18 to 0) to 8, (19 to 0) to 9, (19 to 3) to 12, (19 to 4) to 13, (20 to 0) to 15, (20 to 2) to 18,
        (20 to 3) to 22, (20 to 5) to 32, (21 to 0) to 34, (21 to 2) to 42, (21 to 4) to 46, (21 to 5) to 55,
        (21 to 6) to 63, (21 to 7) to 64, (21 to 9) to 69,
    )
}
