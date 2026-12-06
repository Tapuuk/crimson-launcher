package com.phonelauncher.compat

import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader

/**
 * Loader-provided and platform mod ids shared between [DefaultCompatChecker] and
 * [com.phonelauncher.compat.phonesafe.UnmetRequirements].
 */
internal object BuiltInMods {
    val PLATFORM_IDS = setOf(
        "minecraft", "java",
        "forge", "neoforge", "fml", "javafml", "lowcodefml", "mclanguage", "mcp",
        "fabricloader", "fabric-loader", "fabric_loader",
        "quilt_loader", "quilt-loader", "quilt_base",
    )

    const val MIXIN_EXTRAS = "mixinextras"

    /** Fabric Loader 0.15+ and every NeoForge load MixinExtras as a built-in mod. */
    fun shipsMixinExtras(loader: Loader, loaderVersion: String?): Boolean = when (loader) {
        Loader.NEOFORGE -> true
        Loader.FABRIC -> loaderVersion?.split('.')?.map { it.toIntOrNull() ?: 0 }
            ?.let { v -> v.getOrElse(0) { 0 } > 0 || v.getOrElse(1) { 0 } >= 15 } == true
        else -> false
    }

    fun shipsMixinExtras(instance: Instance): Boolean = shipsMixinExtras(instance.loader, instance.loaderVersion)

    fun isBuiltIn(id: String, loader: Loader? = null, loaderVersion: String? = null): Boolean {
        val lower = id.lowercase()
        if (lower in PLATFORM_IDS) return true
        if (lower == MIXIN_EXTRAS && loader != null && shipsMixinExtras(loader, loaderVersion)) return true
        return false
    }
}
