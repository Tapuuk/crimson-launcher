package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.ModNeed

/** Pairs each mod the loader reports with the mod id it could not find, from the lines of a missing-dependency error. */
internal object MissingNeeds {
    private val FORGE = Regex("""Mod ID: '(?<missing>[\w.-]+)', Requested by: '(?<mod>[\w.-]+)', Expected range: '[^']*', Actual version: '\[MISSING\]'""")
    private val LEGACY = Regex("""MissingModsException: Mod (?<mod>[\w.-]+) \([^)]*\) requires \[(?<missing>[\w.-]+)""")
    private val NEOFORGE = Regex("""Mod (?<mod>[\w.-]+) requires (?<missing>[\w.-]+) .*""")

    fun of(lines: List<String>, mods: List<KnownMod>): List<ModNeed> {
        val byId = mods.filter { it.modId != null }.associateBy { it.modId!!.lowercase() }
        return lines.flatMap { line ->
            listOf(FORGE, LEGACY, NEOFORGE).firstNotNullOfOrNull { it.find(line) }?.let { m ->
                val mod = byId[m.groups["mod"]!!.value.lowercase()] ?: return@let null
                ModNeed(mod.fileName, mod.name ?: mod.modId, mod.modId, m.groups["missing"]!!.value.lowercase(), line.trim().take(MAX_LINE))
            }.let(::listOfNotNull)
        }.distinctBy { it.fileName to it.missing }
    }

    private const val MAX_LINE = 300
}
