package com.phonelauncher.autosetup

import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.RendererId

/**
 * What past launches of this Minecraft version and loader on this phone say about each
 * renderer/API combo. Only the latest decisive launch counts: one that reached the first frame
 * without crashing, or one whose renderer crashed before it. A crash the game or a mod caused says nothing about the renderer.
 */
internal class LocalHistory(history: List<LaunchOutcome>, deviceKey: String, instance: Instance) {

    enum class Standing { WORKED, NEUTRAL, CRASHED_EARLY }

    private data class Combo(val renderer: RendererId, val api: GraphicsApi)

    private val decisive: List<LaunchOutcome> = history
        .filter { it.deviceKey == deviceKey && it.minecraftVersion == instance.minecraftVersion && it.loader == instance.loader }
        .filter { it.worked || it.crashedEarly }

    private val latestDecisive: Map<Combo, LaunchOutcome> = decisive
        .groupBy { Combo(it.renderer, it.graphicsApi) }
        .mapValues { (_, outcomes) -> outcomes.maxBy { it.atEpochMs } }

    private val latestWithDriverEnv: Map<Combo, LaunchOutcome> = decisive
        .filter { it.driverEnv }
        .groupBy { Combo(it.renderer, it.graphicsApi) }
        .mapValues { (_, outcomes) -> outcomes.maxBy { it.atEpochMs } }

    /** True when the latest decisive launch of this combo with its driver env set crashed before its first frame. */
    fun driverEnvCrashedEarly(renderer: RendererId, api: GraphicsApi): Boolean =
        latestWithDriverEnv[Combo(renderer, api)]?.crashedEarly == true

    fun standing(renderer: RendererId, api: GraphicsApi): Standing {
        val last = latestDecisive[Combo(renderer, api)] ?: return Standing.NEUTRAL
        return if (last.worked) Standing.WORKED else Standing.CRASHED_EARLY
    }

    /** Worked combos first (most recent success first), then untried ones in rule order, then early crashes. */
    fun <T> order(items: List<T>, key: (T) -> Pair<RendererId, GraphicsApi>): List<T> {
        fun standingOf(item: T) = key(item).let { (r, a) -> standing(r, a) }
        fun lastAt(item: T) = key(item).let { (r, a) -> latestDecisive[Combo(r, a)]?.atEpochMs ?: 0L }
        val worked = items.filter { standingOf(it) == Standing.WORKED }.sortedByDescending { lastAt(it) }
        val neutral = items.filter { standingOf(it) == Standing.NEUTRAL }
        val crashed = items.filter { standingOf(it) == Standing.CRASHED_EARLY }
        return worked + neutral + crashed
    }

    private val LaunchOutcome.worked: Boolean get() = firstFrameReached && !crashed
    private val LaunchOutcome.crashedEarly: Boolean get() = crashed && rendererFault && !firstFrameReached
}
