package com.phonelauncher.engine.launch

import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.MaxFps
import com.phonelauncher.core.model.VersionRange
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** assets/engine/graphics_api.json: which options.txt key and value select the graphics API. */
@Serializable
data class GraphicsApiMapping(
    val schemaVersion: Int,
    val key: String,
    val values: Map<GraphicsApi, String>,
    val launchArg: String? = null,
    val launchArgValues: Map<GraphicsApi, String> = emptyMap(),
    val minecraft: VersionRange = VersionRange(),
    val verified: Boolean = false,
    val source: String? = null,
) {
    /** The options.txt entry for [api] on [minecraftVersion], or null when that version has no such option. */
    fun entryFor(api: GraphicsApi, minecraftVersion: String): Pair<String, String>? {
        if (!minecraft.contains(minecraftVersion)) return null
        return values[api]?.let { key to it }
    }

    /** Game arguments that force [api] on [minecraftVersion], or none when that version has no such argument. */
    fun argsFor(api: GraphicsApi, minecraftVersion: String): List<String> {
        if (launchArg == null || !minecraft.contains(minecraftVersion)) return emptyList()
        return launchArgValues[api]?.let { listOf(launchArg, it) }.orEmpty()
    }

    companion object {
        const val ASSET = "engine/graphics_api.json"
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): GraphicsApiMapping = json.decodeFromString(serializer(), text)
    }
}

/** Minecraft's options.txt: `key:value` lines. */
object OptionsTxt {
    private const val OPTIONS = "options.txt"

    /**
     * Sets [updates] and drops [remove] in [gameDir]'s options.txt, starting from the modpack's defaults while the game
     * has made none yet (see [GameDefaults]). [ifMissing] adds keys the file has no line for and leaves the others.
     */
    fun write(gameDir: File, updates: Map<String, String>, remove: Set<String> = emptySet(), ifMissing: Map<String, String> = emptyMap()) {
        val changed = rewrite(GameDefaults.current(gameDir, OPTIONS)?.readText(), updates, remove)
        val text = if (ifMissing.isEmpty()) changed else rewrite(changed, ifMissing.filterKeys { valueOf(changed, it) == null })
        gameDir.mkdirs()
        val tmp = File(gameDir, "$OPTIONS.tmp")
        try {
            tmp.writeText(text)
            Files.move(tmp.toPath(), File(gameDir, OPTIONS).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Sets every key in [updates] where it first appears, appending the missing ones, and drops [remove]. The game
     * reads the last line of a key, so later lines of an updated key go. Every other line and the line ending stay.
     */
    fun rewrite(existing: String?, updates: Map<String, String>, remove: Set<String> = emptySet()): String {
        val pending = LinkedHashMap(updates)
        val lines = existing?.lines()?.dropLastWhile { it.isEmpty() }.orEmpty().mapNotNull { line ->
            val sep = line.indexOf(':')
            if (sep <= 0) return@mapNotNull line
            val key = line.substring(0, sep)
            if (key in remove) return@mapNotNull null
            if (key !in updates) return@mapNotNull line
            pending.remove(key)?.let { "$key:$it" }
        }
        val eol = if (existing?.contains("\r\n") == true) "\r\n" else "\n"
        val out = StringBuilder()
        (lines + pending.map { (k, v) -> "$k:$v" }).forEach { out.append(it).append(eol) }
        return out.toString()
    }

    /** The value the game reads: the last line of [key]. */
    fun valueOf(optionsTxt: String, key: String): String? =
        optionsTxt.lineSequence().lastOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()
}

/**
 * The game's frame rate limit in options.txt ([MaxFps] says which key), managed only while an instance has a limit.
 * A marker file keeps the key, the value the launcher wrote and the player's own value from before the first limit,
 * so turning the limit off puts the player's value back, or takes the key out again when there was none. A marker
 * for the other key, left from before the instance moved across 1.7, says nothing about this one and is dropped.
 */
object MaxFpsOption {
    /** The marker's name in the instance folder. */
    const val MARKER_FILE = "max-fps-written"

    /** Stops managing the limit: the value in options.txt stays as it is, and the next launch writes nothing for it. */
    fun forget(instanceDir: File) {
        File(instanceDir, MARKER_FILE).delete()
    }

    sealed interface Change {
        val key: String

        data class Set(override val key: String, val value: String) : Change
        data class Remove(override val key: String) : Change
    }

    data class Marker(val key: String, val written: String, val previous: String?) {
        fun encode(): String = "$key\n$written\n${previous.orEmpty()}\n"

        companion object {
            fun decode(text: String): Marker? {
                val lines = text.lines().map { it.trim() }
                val key = lines.getOrNull(0)?.takeIf { it.firstOrNull()?.isLetter() == true } ?: return null
                val written = lines.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return null
                return Marker(key, written, lines.getOrNull(2)?.takeIf { it.isNotEmpty() })
            }
        }
    }

    /** A launch's options.txt [change] and the [marker] to leave once the game has made it (null deletes it). */
    data class Plan(val change: Change?, val marker: Marker?) {
        val options: Map<String, String> get() = (change as? Change.Set)?.let { mapOf(it.key to it.value) }.orEmpty()
        val removed: List<String> get() = (change as? Change.Remove)?.let { listOf(it.key) }.orEmpty()
    }

    /** What to do with [key] in options.txt for the limit [value] (null when off), given the last launch's [marker]. */
    fun plan(key: String, value: String?, optionsTxt: String?, marker: Marker?): Plan {
        val own = marker?.takeIf { it.key == key }
        val current = optionsTxt?.let { OptionsTxt.valueOf(it, key) }
        if (value != null) return Plan(Change.Set(key, value), Marker(key, value, if (own != null) own.previous else current))
        if (own == null || current != own.written) return Plan(null, null)
        return Plan(own.previous?.let { Change.Set(key, it) } ?: Change.Remove(key), null)
    }

    /** Plans a launch of [minecraftVersion] from [options] and [markerFile]; the game process updates the marker. */
    fun prepare(markerFile: File, options: File, limit: Int?, minecraftVersion: String): Plan? {
        val key = MaxFps.key(minecraftVersion) ?: return null
        val value = limit?.let { MaxFps.option(it, minecraftVersion)?.second }
        val marker = markerFile.takeIf { it.isFile }?.readText()?.let(Marker::decode)
        return plan(key, value, options.parentFile?.let { GameDefaults.current(it, options.name) }?.readText(), marker)
    }
}
