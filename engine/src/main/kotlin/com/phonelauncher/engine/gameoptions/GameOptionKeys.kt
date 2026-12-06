package com.phonelauncher.engine.gameoptions

import com.phonelauncher.core.model.MaxFps
import com.phonelauncher.core.model.MinecraftVersion

/** One `options.txt` line to write: [value] is quoted in the file when [quoted]. */
data class OptionEntry(val key: String, val value: String, val quoted: Boolean = false)

/**
 * A release version as the key table reads it. Ids that are not release numbers (snapshots, Alpha, Beta) have no
 * table: the launcher doesn't know which keys they take, so it writes none.
 */
class GameVersion(val id: String) {
    private val parsed = MinecraftVersion.parseOrNull(id)

    val known: Boolean get() = parsed != null && atLeast("1.3.1")

    fun atLeast(min: String): Boolean = parsed != null && parsed >= MinecraftVersion.parseOrNull(min)!!

    fun before(max: String): Boolean = parsed != null && !atLeast(max)
}

/** The options a preset sets; every other option is the player's. */
enum class PresetKey {
    RENDER_DISTANCE, SIMULATION_DISTANCE, GRAPHICS, CLOUDS, PARTICLES, ENTITY_DISTANCE, BIOME_BLEND, MIPMAPS,
    SMOOTH_LIGHTING, ENTITY_SHADOWS, MAX_FPS, VSYNC, CHUNK_UPDATES,
}

/** The options the player sets by hand, outside the presets. */
enum class PlayerOption { FOV, FOV_EFFECTS, GUI_SCALE, BRIGHTNESS, VIEW_BOBBING, SCREEN_EFFECTS, AUTO_JUMP }

/** What a version's `options.txt` calls each option and how it writes the value; null where the version has no such option. */
object GameOptionKeys {
    /** First versions with each key, from the Minecraft wiki's options.txt page and checked against the matrix's files. */
    private const val NUMERIC_RENDER_DISTANCE = "1.7.2"
    private const val MIPMAPS = "1.7.2"
    private const val RENDER_CLOUDS = "1.8"
    private const val ENTITY_SHADOWS = "1.8.1"
    private const val AUTO_JUMP = "1.10"
    private const val BIOME_BLEND = "1.13"
    private const val GRAPHICS_MODE = "1.16"
    private const val ENTITY_DISTANCE = "1.16"
    private const val EFFECT_SCALES = "1.16.2"
    private const val SIMULATION_DISTANCE = "1.18"
    private const val JSON_VALUES = "1.19"
    private const val CHUNK_UPDATES = "1.18"
    private const val GRAPHICS_PRESET = "1.21.11"

    /** Far, Normal, Short, Tiny: the render distance before it counted chunks. */
    private fun legacyDistance(chunks: Int) = when {
        chunks >= 12 -> "0"
        chunks >= 8 -> "1"
        chunks >= 4 -> "2"
        else -> "3"
    }

    internal fun preset(key: PresetKey, v: GameVersion, p: PresetValues): OptionEntry? = when (key) {
        PresetKey.RENDER_DISTANCE ->
            OptionEntry("renderDistance", if (v.atLeast(NUMERIC_RENDER_DISTANCE)) p.renderDistance.toString() else legacyDistance(p.renderDistance))
        PresetKey.SIMULATION_DISTANCE -> if (v.atLeast(SIMULATION_DISTANCE)) OptionEntry("simulationDistance", p.simulationDistance.toString()) else null
        PresetKey.GRAPHICS -> when {
            v.atLeast(GRAPHICS_PRESET) -> OptionEntry("graphicsPreset", p.graphics.presetName, quoted = true)
            v.atLeast(GRAPHICS_MODE) -> OptionEntry("graphicsMode", p.graphics.mode.toString())
            else -> OptionEntry("fancyGraphics", (p.graphics != Graphics.FAST).toString())
        }
        PresetKey.CLOUDS -> when {
            v.atLeast(RENDER_CLOUDS) -> OptionEntry("renderClouds", p.clouds.value, quoted = v.atLeast(JSON_VALUES))
            else -> OptionEntry("clouds", (p.clouds != Clouds.OFF).toString())
        }
        PresetKey.PARTICLES -> OptionEntry("particles", p.particles.toString())
        PresetKey.ENTITY_DISTANCE -> if (v.atLeast(ENTITY_DISTANCE)) OptionEntry("entityDistanceScaling", p.entityDistance.toString()) else null
        PresetKey.BIOME_BLEND -> if (v.atLeast(BIOME_BLEND)) OptionEntry("biomeBlendRadius", p.biomeBlend.toString()) else null
        PresetKey.MIPMAPS -> if (v.atLeast(MIPMAPS)) OptionEntry("mipmapLevels", p.mipmaps.toString()) else null
        PresetKey.SMOOTH_LIGHTING -> OptionEntry("ao", if (v.atLeast(JSON_VALUES)) p.smoothLighting.toString() else if (p.smoothLighting) "2" else "0")
        PresetKey.ENTITY_SHADOWS -> if (v.atLeast(ENTITY_SHADOWS)) OptionEntry("entityShadows", p.entityShadows.toString()) else null
        PresetKey.MAX_FPS -> maxFps(v, p)
        PresetKey.VSYNC -> OptionEntry("enableVsync", p.vsync.toString())
        PresetKey.CHUNK_UPDATES -> if (v.atLeast(CHUNK_UPDATES)) OptionEntry("prioritizeChunkUpdates", p.chunkUpdates.toString()) else null
    }

    /**
     * The graphics choice and, from 1.21.11, the separate options a named preset stands for: Fabulous is
     * improved transparency, Fast drops see-through leaves and the vignette and halves the weather radius.
     */
    internal fun graphicsEntries(v: GameVersion, graphics: Graphics): List<OptionEntry> {
        val choice = preset(PresetKey.GRAPHICS, v, PresetValues.of(graphics)) ?: return emptyList()
        if (!v.atLeast(GRAPHICS_PRESET)) return listOf(choice)
        val fast = graphics == Graphics.FAST
        return listOf(
            OptionEntry(choice.key, "custom", quoted = true),
            OptionEntry("improvedTransparency", (graphics == Graphics.FABULOUS).toString()),
            OptionEntry("cutoutLeaves", (!fast).toString()),
            OptionEntry("vignette", (!fast).toString()),
            OptionEntry("weatherRadius", if (fast) "5" else "10"),
        )
    }

    /** Before 1.7 the limit is `fpsLimit`: 2 is Power saver (35 FPS), 1 Balanced (120) and 0 Max (200). */
    private fun maxFps(v: GameVersion, p: PresetValues): OptionEntry? = when (MaxFps.key(v.id)) {
        MaxFps.KEY -> OptionEntry(MaxFps.KEY, p.maxFps.toString())
        MaxFps.LEGACY_KEY -> OptionEntry(MaxFps.LEGACY_KEY, if (p.maxFps <= MaxFps.LEGACY_CAP_FPS) MaxFps.LEGACY_POWER_SAVER else if (p.maxFps >= 120) "0" else "1")
        else -> null
    }

    /** Clouds are Off or On before 1.8, which has no Fast. */
    fun hasFastClouds(v: GameVersion) = v.atLeast(RENDER_CLOUDS)

    /** The settings [v]'s file has a key for. */
    fun available(v: GameVersion): Set<PresetKey> =
        if (!v.known) emptySet() else PresetKey.entries.filter { preset(it, v, PresetValues.VANILLA) != null }.toSet()

    /** Far, Normal, Short, Tiny, as the chunks they mean. */
    private fun legacyChunks(step: Int) = when (step) { 0 -> 16; 1 -> 8; 2 -> 4; else -> 2 }

    /**
     * The values [v]'s file holds, read through [raw] (a key's value without quotes, or null); an option the file has
     * no line for keeps the vanilla default. [graphics] is read apart, since it depends on more than one key.
     */
    internal fun read(v: GameVersion, graphics: Graphics, raw: (String) -> String?): PresetValues {
        var s = PresetValues.VANILLA.copy(graphics = graphics)
        fun value(k: PresetKey) = preset(k, v, PresetValues.VANILLA)?.key?.let(raw)
        value(PresetKey.RENDER_DISTANCE)?.toIntOrNull()?.let { s = s.copy(renderDistance = if (v.atLeast(NUMERIC_RENDER_DISTANCE)) it else legacyChunks(it)) }
        value(PresetKey.SIMULATION_DISTANCE)?.toIntOrNull()?.let { s = s.copy(simulationDistance = it) }
        value(PresetKey.CLOUDS)?.let { c -> s = s.copy(clouds = when (c.lowercase()) { "false" -> Clouds.OFF; "fast" -> Clouds.FAST; else -> Clouds.FANCY }) }
        value(PresetKey.PARTICLES)?.toIntOrNull()?.let { s = s.copy(particles = it) }
        value(PresetKey.ENTITY_DISTANCE)?.toDoubleOrNull()?.let { s = s.copy(entityDistance = it) }
        value(PresetKey.BIOME_BLEND)?.toIntOrNull()?.let { s = s.copy(biomeBlend = it) }
        value(PresetKey.MIPMAPS)?.toIntOrNull()?.let { s = s.copy(mipmaps = it) }
        value(PresetKey.SMOOTH_LIGHTING)?.let { a -> s = s.copy(smoothLighting = a != "0" && !a.equals("false", ignoreCase = true)) }
        value(PresetKey.ENTITY_SHADOWS)?.toBooleanStrictOrNull()?.let { s = s.copy(entityShadows = it) }
        value(PresetKey.MAX_FPS)?.toIntOrNull()?.let { f ->
            s = s.copy(maxFps = if (MaxFps.key(v.id) == MaxFps.LEGACY_KEY) when (f) { 2 -> 30; 1 -> 60; else -> 120 } else f)
        }
        value(PresetKey.VSYNC)?.toBooleanStrictOrNull()?.let { s = s.copy(vsync = it) }
        value(PresetKey.CHUNK_UPDATES)?.toIntOrNull()?.let { s = s.copy(chunkUpdates = it) }
        return s
    }

    /** The key a player option lives under on [v], or null when the version has none. */
    fun key(option: PlayerOption, v: GameVersion): String? = when (option) {
        PlayerOption.FOV -> "fov"
        PlayerOption.FOV_EFFECTS -> if (v.atLeast(EFFECT_SCALES)) "fovEffectScale" else null
        PlayerOption.GUI_SCALE -> "guiScale"
        PlayerOption.BRIGHTNESS -> "gamma"
        PlayerOption.VIEW_BOBBING -> "bobView"
        PlayerOption.SCREEN_EFFECTS -> if (v.atLeast(EFFECT_SCALES)) "screenEffectScale" else null
        PlayerOption.AUTO_JUMP -> if (v.atLeast(AUTO_JUMP)) "autoJump" else null
    }

    /** The first-start screens the launcher turns off by writing these keys when the file has none. */
    fun promptSkips(version: String): Map<String, String> {
        val v = GameVersion(version)
        return buildMap {
            if (v.atLeast("1.19.3")) put("telemetryOptInExtra", "false")
            if (v.atLeast("1.19.4")) put("onboardAccessibility", "false")
        }
    }
}
