package com.phonelauncher.app.domain

import com.phonelauncher.compat.index.JavaChoice
import com.phonelauncher.compat.index.ModJava
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance

private const val MAX_JAVA = 30

/**
 * The runtime the turned-on mods need, when that is higher than the game alone asks for: the lowest bundled Java that
 * meets the game's minimum and every mod's `java` requirement. Null when the player picked a runtime or no mod asks for more.
 */
suspend fun ModJava.raisedFor(engine: Engine, instance: Instance, installed: List<InstalledMod>): JavaChoice? {
    if (instance.settings.runtimeOverride != null) return null
    val floor = instance.javaMajorVersion ?: guessJavaMajor(instance.minecraftVersion)
    val runtimes = (floor..MAX_JAVA).mapNotNull { engine.runtimeFor(it)?.majorVersion }.distinct()
    val base = runtimes.firstOrNull() ?: return null
    return choose(instance, installed, floor, runtimes).takeIf { it.major > base }
}
