package com.phonelauncher.engine.gameoptions

import com.phonelauncher.core.model.DeviceProfile
import kotlin.math.ceil

enum class Graphics(val mode: Int, val presetName: String) {
    FAST(0, "fast"), FANCY(1, "fancy"), FABULOUS(2, "fabulous"),
}

enum class Clouds(val value: String) { OFF("false"), FAST("fast"), FANCY("true") }

/** The values behind a preset; [resolutionPx] is the short side the game renders at, null for the screen's own. */
data class PresetValues(
    val renderDistance: Int,
    val simulationDistance: Int,
    val graphics: Graphics,
    val clouds: Clouds,
    /** 0 All, 1 Decreased, 2 Minimal. */
    val particles: Int,
    val entityDistance: Double,
    val biomeBlend: Int,
    val mipmaps: Int,
    val smoothLighting: Boolean,
    val entityShadows: Boolean,
    val maxFps: Int,
    val vsync: Boolean,
    /** 0 Threaded, 1 Semi blocking, 2 Fully blocking. */
    val chunkUpdates: Int,
    val resolutionPx: Int?,
) {
    companion object {
        /** What a fresh vanilla instance holds, for options the file doesn't have yet. */
        val VANILLA = PresetValues(12, 12, Graphics.FANCY, Clouds.FANCY, 0, 1.0, 2, 4, true, true, 120, true, 0, null)

        /** Values for a call that only needs [graphics] to be right. */
        fun of(graphics: Graphics) = GamePreset.BALANCED.settings.copy(graphics = graphics)
    }
}

/** Max uses Fancy graphics; Fabulous is only picked by hand. */
enum class GamePreset(val settings: PresetValues, internal val fallbackPercent: Int) {
    BATTERY(PresetValues(6, 5, Graphics.FAST, Clouds.OFF, 2, 0.5, 0, 0, false, false, 30, false, 0, 540), 50),
    BALANCED(PresetValues(8, 6, Graphics.FAST, Clouds.FAST, 1, 0.75, 1, 2, true, false, 60, false, 0, 720), 70),
    QUALITY(PresetValues(12, 10, Graphics.FANCY, Clouds.FANCY, 0, 1.0, 2, 4, true, true, 90, false, 1, 1080), 100),
    MAX(PresetValues(16, 12, Graphics.FANCY, Clouds.FANCY, 0, 1.5, 3, 4, true, true, 120, false, 1, null), 100),
    ;

    /** What the Game tab says about the preset. */
    val chunks: Int get() = settings.renderDistance
    val fps: Int get() = settings.maxFps
    val fancy: Boolean get() = settings.graphics != Graphics.FAST

    /** The launcher's resolution scale this preset sets on a screen with [screenShortSidePx], in whole 5 % steps from 25 to 100. */
    fun resolutionPercent(screenShortSidePx: Int?): Int {
        val target = settings.resolutionPx
        if (target == null) return 100
        if (screenShortSidePx == null || screenShortSidePx <= 0) return fallbackPercent
        val percent = ceil(100.0 * target / screenShortSidePx / STEP).toInt() * STEP
        return percent.coerceIn(MIN_PERCENT, 100)
    }

    private companion object {
        const val STEP = 5
        const val MIN_PERCENT = 25
    }
}

/** The preset the Game tab marks as recommended: from the phone's RAM and SoC, never Max. */
object RecommendedPreset {
    private const val GB = 1024L * 1024 * 1024
    private val FLAGSHIP_SOC = Regex("""^(SM8\d{3}|SM7[5-9]\d{2}|MT69\d{2}|MT68[5-9]\d|S5E9\d{3}|GS\d{3}|zuma.*|ripple.*|tensor.*)$""", RegexOption.IGNORE_CASE)

    fun of(device: DeviceProfile): GamePreset {
        val flagship = device.socModel?.let { FLAGSHIP_SOC.matches(it.trim()) } == true
        val bigCores = device.cpuMaxFreqKhz.filterNotNull().distinct().size > 1
        return when {
            device.totalMemBytes < 4 * GB || device.cpuCores < 6 || !bigCores -> GamePreset.BATTERY
            device.totalMemBytes >= 8 * GB && flagship -> GamePreset.QUALITY
            else -> GamePreset.BALANCED
        }
    }
}
