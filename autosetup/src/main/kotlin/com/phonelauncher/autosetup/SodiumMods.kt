package com.phonelauncher.autosetup

import com.phonelauncher.core.model.InstalledMod

/** Sodium and its ports, whose renderer needs more OpenGL than Krypton Wrapper offers. */
object SodiumMods {
    private val IDS = setOf("sodium", "embeddium", "rubidium", "magnesium", "celeritas", "vintagium")
    private val FILE = Regex("^(${IDS.joinToString("|")})[-_ +.]", RegexOption.IGNORE_CASE)

    /** The first turned-on Sodium-class mod, by its jar id or, for jars nobody read yet, its file name. */
    fun find(mods: List<InstalledMod>): InstalledMod? = mods.firstOrNull { m ->
        m.enabled && (m.metadata?.modId?.lowercase()?.let { it in IDS } ?: FILE.containsMatchIn(m.fileName))
    }

    fun name(mod: InstalledMod): String =
        mod.metadata?.name ?: FILE.find(mod.fileName)?.groupValues?.get(1)?.replaceFirstChar { it.uppercase() } ?: mod.fileName
}
