package com.phonelauncher.engine.gameoptions

import com.phonelauncher.engine.launch.GameDefaults
import com.phonelauncher.engine.launch.OptionsTxt
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the Game tab shows for the preset row. */
sealed interface PresetState {
    /** No preset-owned option is in the file yet, so the game's own defaults apply. */
    data object Unset : PresetState

    data class Is(val preset: GamePreset) : PresetState

    /** The values differ from every preset. */
    data object Custom : PresetState
}

/** Which preset row the Game tab marks, and so whether the preset-owned options can be edited. */
sealed interface PresetSelection {
    data class Named(val preset: GamePreset) : PresetSelection

    /** The options are the player's own: they picked Custom, or the file drifted from every preset. */
    data object Custom : PresetSelection

    data object None : PresetSelection

    /** The options below the presets take edits only under Custom. */
    val editable: Boolean get() = this is Custom

    companion object {
        fun of(state: PresetState, customPicked: Boolean): PresetSelection = when {
            customPicked -> Custom
            state is PresetState.Is -> Named(state.preset)
            state == PresetState.Custom -> Custom
            else -> None
        }
    }
}

/** The player's own options as the file has them; null where the version has no such option. */
data class PlayerValues(
    val fovDegrees: Int,
    val fovEffects: Double?,
    val guiScale: Int,
    val brightness: Double,
    val viewBobbing: Boolean,
    val screenEffects: Double?,
    val autoJump: Boolean?,
    val graphics: Graphics?,
)

/** Reading and changing the game's `options.txt` for one instance's game folder. */
class GameOptionsFile(private val gameDir: File) {
    private val options = File(gameDir, "options.txt")

    /** The text the game would read: its own file, else the modpack's default for it, else nothing. */
    fun text(): String? = GameDefaults.current(gameDir, "options.txt")?.readText()

    fun presetState(version: String, resolutionPercent: Int?, screenShortSidePx: Int?): PresetState =
        presetState(text(), version, resolutionPercent, screenShortSidePx)

    fun player(version: String): PlayerValues = player(text(), version)

    /** Writes [preset]'s options for [version]; the caller sets the resolution scale. */
    fun apply(preset: GamePreset, version: String) = write(presetEntries(preset, version))

    fun settings(version: String): PresetValues? = settings(text(), version)

    /** Applies [transform] to the file's settings and writes only the options it changed. */
    fun change(version: String, transform: (PresetValues) -> PresetValues) {
        val v = GameVersion(version)
        val before = settings(version) ?: return
        val had = entries(v, before).associate { it.key to it.value }
        write(entries(v, transform(before)).filter { had[it.key] != it.value })
    }

    /**
     * After the game's first launch of an instance: puts [graphics] back, since 26.x resets the graphics choice then.
     * Returns whether it ran, which it does only on a file the game has written.
     */
    fun reapplyGraphicsAfterFirstLaunch(graphics: Graphics, version: String): Boolean {
        if (!writtenByGame(text())) return false
        setGraphics(graphics, version)
        return true
    }

    fun setGraphics(graphics: Graphics, version: String) {
        val v = GameVersion(version)
        write(GameOptionKeys.graphicsEntries(v, graphics))
    }

    fun setFov(degrees: Int) = write(listOf(PlayerEntries.fov(degrees)))

    fun setFraction(option: PlayerOption, value: Double, version: String) =
        PlayerEntries.fraction(option, GameVersion(version), value)?.let { write(listOf(it)) }

    fun setGuiScale(scale: Int) = write(listOf(PlayerEntries.guiScale(scale)))

    fun setFlag(option: PlayerOption, on: Boolean, version: String) =
        PlayerEntries.flag(option, GameVersion(version), on)?.let { write(listOf(it)) }

    private fun write(entries: List<OptionEntry>) {
        if (entries.isEmpty()) return
        val before = text()
        val after = GameOptionsText.apply(before, entries)
        if (after == before && options.isFile) return
        gameDir.mkdirs()
        val tmp = File(gameDir, "options.txt.tmp")
        try {
            tmp.writeText(after)
            Files.move(tmp.toPath(), options.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    companion object {
        /** The field of view slider's range in degrees. */
        val FOV_RANGE: IntRange = PlayerEntries.FOV_MIN..PlayerEntries.FOV_MAX

        internal fun presetEntries(preset: GamePreset, version: String): List<OptionEntry> {
            val v = GameVersion(version)
            if (!v.known) return emptyList()
            return entries(v, preset.settings)
        }

        private fun entries(v: GameVersion, values: PresetValues): List<OptionEntry> = PresetKey.entries.flatMap {
            if (it == PresetKey.GRAPHICS) GameOptionKeys.graphicsEntries(v, values.graphics) else listOfNotNull(GameOptionKeys.preset(it, v, values))
        }

        /** The preset-owned options as [text] holds them; null for a version the launcher has no table for. */
        fun settings(text: String?, version: String): PresetValues? {
            val v = GameVersion(version)
            if (!v.known) return null
            return GameOptionKeys.read(v, graphics(text, v) ?: Graphics.FANCY) { key -> text?.let { GameOptionsText.value(it, key) } }
        }

        /** The game starts its file with a `version` line, so a file with one has been saved by the game itself. */
        fun writtenByGame(text: String?): Boolean = text != null && OptionsTxt.valueOf(text, "version") != null

        /** Whether the graphics choice written now would be reset by the game's first launch: 26.x on a file the game hasn't saved yet. */
        fun resetsOnFirstLaunch(version: String, text: String?): Boolean = GameVersion(version).atLeast("1.21.11") && !writtenByGame(text)

        /** Which of the settings [version]'s file has a key for. */
        fun available(version: String): Set<PresetKey> = GameOptionKeys.available(GameVersion(version))

        fun hasFastClouds(version: String) = GameOptionKeys.hasFastClouds(GameVersion(version))

        fun presetState(text: String?, version: String, resolutionPercent: Int?, screenShortSidePx: Int?): PresetState {
            if (!GameVersion(version).known || text == null) return PresetState.Unset
            val owned = GamePreset.entries.flatMap { presetEntries(it, version) }.map { it.key }.toSet()
            if (owned.none { GameOptionsText.value(text, it) != null }) return PresetState.Unset
            val match = GamePreset.entries.firstOrNull { preset ->
                resolutionPercent == preset.resolutionPercent(screenShortSidePx) &&
                    presetEntries(preset, version).all { GameOptionsText.matches(text, it) }
            }
            return match?.let { PresetState.Is(it) } ?: PresetState.Custom
        }

        fun player(text: String?, version: String): PlayerValues {
            val v = GameVersion(version)
            fun number(option: PlayerOption, default: Double) =
                GameOptionKeys.key(option, v)?.let { k -> text?.let { GameOptionsText.value(it, k) }?.toDoubleOrNull() } ?: default
            fun flag(option: PlayerOption, default: Boolean) =
                GameOptionKeys.key(option, v)?.let { k -> text?.let { GameOptionsText.value(it, k) }?.toBooleanStrictOrNull() } ?: default
            val fov = number(PlayerOption.FOV, 0.0)
            return PlayerValues(
                fovDegrees = (70 + 40 * fov).roundToInt().coerceIn(PlayerEntries.FOV_MIN, PlayerEntries.FOV_MAX),
                fovEffects = GameOptionKeys.key(PlayerOption.FOV_EFFECTS, v)?.let { number(PlayerOption.FOV_EFFECTS, 1.0) },
                guiScale = number(PlayerOption.GUI_SCALE, 0.0).roundToInt().coerceAtLeast(0),
                brightness = number(PlayerOption.BRIGHTNESS, 0.5).coerceIn(0.0, 1.0),
                viewBobbing = flag(PlayerOption.VIEW_BOBBING, true),
                screenEffects = GameOptionKeys.key(PlayerOption.SCREEN_EFFECTS, v)?.let { number(PlayerOption.SCREEN_EFFECTS, 1.0) },
                autoJump = GameOptionKeys.key(PlayerOption.AUTO_JUMP, v)?.let { flag(PlayerOption.AUTO_JUMP, false) },
                graphics = graphics(text, v),
            )
        }

        /** A `custom` preset is the separate options the game keeps: Fabulous with improved transparency, Fast without see-through leaves. */
        private fun customGraphics(text: String): Graphics = when {
            GameOptionsText.value(text, "improvedTransparency") == "true" -> Graphics.FABULOUS
            GameOptionsText.value(text, "cutoutLeaves") == "false" -> Graphics.FAST
            else -> Graphics.FANCY
        }

        private fun graphics(text: String?, v: GameVersion): Graphics? {
            if (!v.known) return null
            val entry = GameOptionKeys.preset(PresetKey.GRAPHICS, v, GamePreset.BALANCED.settings) ?: return null
            val raw = text?.let { GameOptionsText.value(it, entry.key) } ?: return Graphics.FANCY
            if (entry.key == "graphicsPreset" && raw.equals("custom", ignoreCase = true)) return customGraphics(text)
            return Graphics.entries.firstOrNull { g ->
                GameOptionKeys.preset(PresetKey.GRAPHICS, v, GamePreset.BALANCED.settings.copy(graphics = g))?.value.equals(raw, ignoreCase = true)
            }
        }
    }
}

/** The text-level reading and writing of `options.txt` lines. */
internal object GameOptionsText {
    /** The last line of [key], without quotes: the one the game reads. */
    fun value(text: String, key: String): String? = OptionsTxt.valueOf(text, key)?.removeSurrounding("\"")

    /**
     * Sets [entries] where the keys already are, or at the end. A key keeps the quotes its line has, since an entry
     * is quoted by version and a file may come from another one; a key with no line takes the entry's own form.
     */
    fun apply(existing: String?, entries: List<OptionEntry>): String {
        val updates = LinkedHashMap<String, String>()
        for (e in entries) {
            val raw = existing?.let { OptionsTxt.valueOf(it, e.key) }
            val quoted = if (raw != null) raw.startsWith("\"") else e.quoted
            updates[e.key] = if (quoted) "\"${e.value}\"" else e.value
        }
        return OptionsTxt.rewrite(existing, updates)
    }

    /** Smooth lighting is 0/1/2 before 1.19 and true/false after; both read as on or off here. */
    private fun smoothLighting(key: String, value: String) =
        if (key != "ao") value else when (value) { "0" -> "false"; "1", "2" -> "true"; else -> value }

    /** Whether the file's value for [entry]'s key is the entry's: numbers by value, the rest ignoring case. */
    fun matches(text: String, entry: OptionEntry): Boolean {
        val actual = value(text, entry.key)?.let { smoothLighting(entry.key, it) } ?: return false
        val wanted = smoothLighting(entry.key, entry.value)
        val a = actual.toDoubleOrNull()
        val b = wanted.toDoubleOrNull()
        return if (a != null && b != null) abs(a - b) < 1e-6 else actual.equals(wanted, ignoreCase = true)
    }
}

internal object PlayerEntries {
    const val FOV_MIN = 30
    const val FOV_MAX = 110

    /** The slider's 30 to 110 degrees stored as -1 to 1 around 70. */
    fun fov(degrees: Int) = OptionEntry("fov", ((degrees.coerceIn(FOV_MIN, FOV_MAX) - 70) / 40.0).toString())

    fun fraction(option: PlayerOption, v: GameVersion, value: Double): OptionEntry? {
        val key = GameOptionKeys.key(option, v) ?: return null
        return OptionEntry(key, ((value.coerceIn(0.0, 1.0) * 100).roundToInt() / 100.0).toString())
    }

    fun guiScale(scale: Int) = OptionEntry("guiScale", scale.coerceAtLeast(0).toString())

    fun flag(option: PlayerOption, v: GameVersion, on: Boolean): OptionEntry? =
        GameOptionKeys.key(option, v)?.let { OptionEntry(it, on.toString()) }
}
