package com.phonelauncher.app.ui.instance.modpack

import com.phonelauncher.content.modpack.PackVersion
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersion

/**
 * A pack's versions split by whether they keep the instance's Minecraft version and loader, newest first in each.
 * [preselect] is the newest version that keeps them, or the installed one when nothing newer does.
 */
data class PackVersionChoice(
    val same: List<PackVersion>,
    val other: List<PackVersion>,
    val upToDate: Boolean,
    val preselect: PackVersion?,
)

fun choosePackVersion(instance: Instance?, installedId: String?, versions: List<PackVersion>): PackVersionChoice {
    val (same, other) = versions.partition { instance == null || it.keeps(instance) }
    val installed = versions.firstOrNull { it.id == installedId }
    val newest = same.firstOrNull()
    val upToDate = newest == null || newest.id == installedId ||
        (installed != null && newest.published.orEmpty() <= installed.published.orEmpty())
    return PackVersionChoice(same, other, upToDate, if (upToDate) installed else newest)
}

private fun PackVersion.keeps(instance: Instance): Boolean =
    instance.minecraftVersion in gameVersions && targetLoader(instance) == instance.loader

private fun PackVersion.knownLoaders(): List<Loader> =
    loaders.mapNotNull { name -> Loader.entries.firstOrNull { it != Loader.VANILLA && it.name.equals(name, ignoreCase = true) } }

/** The Minecraft version installing this version gives [instance]: its own if the version lists it, else the newest listed. */
fun PackVersion.targetMinecraft(instance: Instance): String =
    if (instance.minecraftVersion in gameVersions) {
        instance.minecraftVersion
    } else {
        gameVersions.maxWithOrNull(compareBy(nullsFirst<MinecraftVersion>()) { v: String -> MinecraftVersion.parseOrNull(v) }) ?: instance.minecraftVersion
    }

fun PackVersion.targetLoader(instance: Instance): Loader {
    val known = knownLoaders()
    return when {
        known.isEmpty() -> Loader.VANILLA
        instance.loader in known -> instance.loader
        else -> known.first()
    }
}
