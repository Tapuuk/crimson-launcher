package com.phonelauncher.app.domain

import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.compat.phonesafe.UnmetRequirements
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import javax.inject.Inject

/** What the install scan found: mods that still can't start, mods it added so others can, and mods it turned off, one step each. */
data class ScanReport(val wontStart: List<WontStart>, val newerBuilds: List<NewerBuild>, val off: List<OffStep> = emptyList())

/**
 * One mod the install turned off by default. With [missing] the mod [needs] an id that isn't in the pack or on Modrinth;
 * without it, [needs] is the name of another mod that was turned off.
 */
data class OffStep(val mod: String, val needs: String, val missing: Boolean) {
    /** One work-output string, escaping delimiters so mod names containing '|' never corrupt decoding. */
    fun encode() = listOf(WontStart.escapeField(mod), WontStart.escapeField(needs), if (missing) "1" else "0").joinToString("|")

    companion object {
        fun decode(s: String): OffStep? {
            val p = s.split('|')
            return if (p.size < 3) null else OffStep(WontStart.unescapeField(p[0]), WontStart.unescapeField(p[1]), p[2] == "1")
        }

        /** The steps of [off], in the order the mods were turned off: each root, then what needed it. */
        fun of(off: List<PhoneSafeEntry>): List<OffStep> = off.map { e ->
            val name = e.name ?: e.fileName.orEmpty()
            if (e.cause == PhoneSafeCause.UNOBTAINABLE) OffStep(name, e.needs.orEmpty(), true)
            else OffStep(name, off.firstOrNull { it.key == e.needs }?.let { it.name ?: it.fileName }.orEmpty().ifEmpty { e.needs.orEmpty() }, false)
        }
    }
}

/** Checks a freshly installed pack against what its own jars say they need, which the review can't see before the files are down. */
class InstallScan @Inject constructor(
    private val mods: ModInstaller,
    private val deps: ModDepsReader,
    private val newer: NewerBuilds,
    private val unobtainable: UnobtainableMods,
    private val phoneSafe: PhoneSafeMode,
) {
    suspend fun run(instance: Instance, plan: ModpackPlan, skipped: Set<String>): ScanReport {
        var installed = mods.installed(instance)
        var names = namesOf(installed)
        var unmet = UnmetRequirements.find(deps.read(instance, installed), instance.loader, instance.loaderVersion)
        val chosenOut = WontStart.skippedKeys(plan, skipped)
        val added = newer.install(instance, unmet.filterNot { isChosenOut(it, chosenOut) }) { names[it] ?: it }
        if (added.isNotEmpty()) {
            installed = mods.installed(instance)
            names = namesOf(installed)
            unmet = UnmetRequirements.find(deps.read(instance, installed), instance.loader, instance.loaderVersion)
        }
        val whys = unmet.associateWith { WontStart.whyMissing(it, plan, skipped) }
        val gone = unobtainable.of(instance, whys.filter { (u, why) -> why == null && !isChosenOut(u, chosenOut) }.keys.map { it.needs })
        val sure = unmet.filter { whys[it] == WontStart.Why.NOT_ON_MODRINTH || it.needs in gone }
        val off = if (sure.isEmpty()) emptyList() else phoneSafe.turnOffUnobtainable(instance, sure.map { PhoneSafeMode.Unmet(it.fileName, it.needs) }, seen = true).off
        if (off.isNotEmpty()) {
            installed = mods.installed(instance)
            names = namesOf(installed)
            unmet = UnmetRequirements.find(deps.read(instance, installed), instance.loader, instance.loaderVersion)
        }
        return ScanReport(WontStart.report(unmet, { names[it] ?: it }, plan, skipped), added, OffStep.of(off))
    }

    private fun isChosenOut(u: UnmetRequirement, chosenOut: List<String>) =
        WontStart.norm(u.needs).let { id -> id.isNotEmpty() && chosenOut.any { k -> WontStart.matchesId(k, id) } }

    private fun namesOf(installed: List<com.phonelauncher.core.model.InstalledMod>) =
        installed.associate { it.fileName to (it.metadata?.name?.takeIf(String::isNotBlank) ?: it.fileName.removeSuffix(".jar")) }
}
