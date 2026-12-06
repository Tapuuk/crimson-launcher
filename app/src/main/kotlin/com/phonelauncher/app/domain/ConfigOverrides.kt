package com.phonelauncher.app.domain

import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererId
import java.util.Collections

/**
 * Puts the player's own choices on top of the automatic config: an instance's setting wins over the global
 * default, which wins over auto-setup. An instance that overrides the Java arguments or environment variables
 * uses its own instead of the global ones. A memory choice stays at or under [maxHeapMb], the device's safe
 * heap. Safe to call on a config that already has them.
 */
fun LaunchConfig.withOverrides(settings: InstanceSettings, defaults: LaunchDefaults = LaunchDefaults(), maxHeapMb: Int? = null): LaunchConfig {
    var c = this
    settings.rendererOverride?.let { r ->
        if (r != c.renderer) c = c.copy(renderer = r, reasons = c.reasons + Reason("user_chose_mode", fallbackText = "You picked this renderer."))
    }
    settings.graphicsApiOverride?.let { api ->
        if (api != c.graphicsApi) c = c.copy(graphicsApi = api, reasons = c.reasons + Reason("user_chose_api", fallbackText = "You picked this graphics API."))
    }
    (settings.heapMbOverride ?: defaults.maxHeapMb)?.let { maxHeapMb?.let { max -> it.coerceAtMost(max) } ?: it }?.let { heap ->
        if (heap != c.heapMb) {
            val args = c.jvmArgs.map {
                when {
                    it.startsWith("-Xmx") -> "-Xmx${heap}M"
                    it.startsWith("-Xms") -> "-Xms${minOf(512, heap)}M"
                    else -> it
                }
            }
            c = c.copy(heapMb = heap, minHeapMb = c.minHeapMb?.coerceAtMost(heap), jvmArgs = args, reasons = c.reasons + Reason("user_chose_ram", fallbackText = "You set the memory yourself."))
        }
    }
    val min = (settings.minHeapMbOverride ?: defaults.minHeapMb)?.coerceAtMost(c.heapMb)
    if (min != null && min != c.minHeapMb) {
        c = c.copy(minHeapMb = min, jvmArgs = c.jvmArgs.map { if (it.startsWith("-Xms")) "-Xms${min}M" else it })
    }
    // Checked as a whole list, since flags like --add-opens repeat with different values. The heap flags are left out
    // of the check: the lines above rewrite them, and the engine sets its own anyway.
    val extra = if (settings.overridesJvmArgs) settings.extraJvmArgs else defaults.jvmArgs
    if (extra.isNotEmpty() && Collections.indexOfSubList(c.jvmArgs.withoutHeapFlags(), extra.withoutHeapFlags()) < 0) c = c.copy(jvmArgs = c.jvmArgs + extra)
    val env = if (settings.overridesEnv) settings.env else defaults.env
    if (env.any { (k, v) -> c.env[k] != v }) c = c.copy(env = c.env + env)
    (settings.resolutionScalePercent ?: defaults.resolutionScalePercent)?.let { pct ->
        val scale = pct.coerceIn(MIN_SCALE_PERCENT, 100) / 100f
        if (scale != c.display.resolutionScale) c = c.copy(display = c.display.copy(resolutionScale = scale))
    }
    if (settings.maxFps != c.display.maxFps) c = c.copy(display = c.display.copy(maxFps = settings.maxFps))
    (settings.sustainedPerformance ?: defaults.sustainedPerformance)?.let { on ->
        if (on != c.display.sustainedPerformance) {
            val reasons = if (on) c.reasons else c.reasons.filterNot { it.code == "sustained_performance" }
            c = c.copy(display = c.display.copy(sustainedPerformance = on), reasons = reasons)
        }
    }
    return c
}

private fun List<String>.withoutHeapFlags() = filterNot { it.startsWith("-Xmx") || it.startsWith("-Xms") }

/** The player's renderer pick when [minecraftVersion] is outside its range. The setting stays, but a launch uses Auto. */
fun unrunnablePick(settings: InstanceSettings, minecraftVersion: String, renderers: List<RendererCapability>): RendererId? =
    settings.rendererOverride?.takeIf { id -> renderers.firstOrNull { it.id == id }?.minecraft?.admits(minecraftVersion) == false }

fun InstanceSettings.runnableFor(minecraftVersion: String, renderers: List<RendererCapability>): InstanceSettings =
    if (unrunnablePick(this, minecraftVersion, renderers) != null) copy(rendererOverride = null) else this

/** Puts the launcher-wide display choices on top of the automatic config. */
fun LaunchConfig.withAppSettings(app: AppSettings): LaunchConfig =
    if (app.ignoreNotch == display.drawUnderCutout) this else copy(display = display.copy(drawUnderCutout = app.ignoreNotch))

/** The resolution scale in percent: the instance's, then the global default, then [autoPercent]. */
fun resolutionScalePercent(settings: InstanceSettings, defaults: LaunchDefaults, autoPercent: Int): Int =
    (settings.resolutionScalePercent ?: defaults.resolutionScalePercent ?: autoPercent).coerceIn(MIN_SCALE_PERCENT, 100)

const val MIN_SCALE_PERCENT = 25

/** Time a session adds to the instance's play time: only sessions that showed the game count. */
fun playTimeMs(startedAtMs: Long, endedAtMs: Long, firstFrameReached: Boolean): Long =
    if (firstFrameReached) (endedAtMs - startedAtMs).coerceAtLeast(0) else 0

/** Java major the instance asks for: the player's pick, else the installed version's; the engine picks the runtime from it. */
fun requestedJavaMajor(instance: Instance): Int? = instance.settings.runtimeOverride ?: instance.javaMajorVersion

/** Java version a Minecraft release needs, for when the instance isn't installed yet. */
fun guessJavaMajor(minecraftVersion: String): Int {
    val parts = minecraftVersion.split('.').mapNotNull { it.toIntOrNull() }
    if (parts.firstOrNull()?.let { it >= 26 } == true) return 25
    if (parts.firstOrNull() != 1) return 21
    val minor = parts.getOrElse(1) { 0 }
    val patch = parts.getOrElse(2) { 0 }
    return when {
        minor > 20 || (minor == 20 && patch >= 5) -> 21
        minor >= 18 -> 17
        minor == 17 -> 16
        else -> 8
    }
}
