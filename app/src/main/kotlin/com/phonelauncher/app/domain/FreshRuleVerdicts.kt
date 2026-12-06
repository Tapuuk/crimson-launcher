package com.phonelauncher.app.domain

import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import javax.inject.Inject

/**
 * Adds the phone-compatibility rules the app ships now to mods whose stored verdict was made before those rules existed,
 * so a crash can be blamed on them. Mods from the instance's modpack get the phone checks only, as at install.
 */
class FreshRuleVerdicts @Inject constructor(
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val packs: ManagedPacks,
    private val modIndex: JarModIndex? = null,
) {
    constructor(compat: CompatChecker, contexts: CompatContexts, packs: ManagedPacks) :
        this(compat, contexts, packs, null)

    suspend fun apply(instance: Instance, mods: List<InstalledMod>): List<InstalledMod> {
        if (mods.isEmpty()) return mods
        val ctx = contexts.forInstance(instance)
        val pack = packs.load(instance.id)
        val packFiles = pack?.files?.values?.map { it.lowercase() }?.toSet().orEmpty()
        return mods.map { mod ->
            if (mod.verdict?.level == Level.BROKEN) return@map mod
            val meta = mod.metadata ?: modIndex?.cached(mod.sha1)?.let { idx ->
                ModMetadata(
                    source = ModSource.LOCAL,
                    modId = idx.modId,
                    name = idx.name ?: mod.fileName,
                    version = idx.version,
                    sha1 = mod.sha1,
                )
            } ?: return@map mod
            val inPack = mod.sha1.lowercase() in packFiles || (pack == null && instance.modpackSource != null)
            val fresh = runCatching {
                compat.quick(meta, if (inPack) ctx.copy(modpack = true) else ctx)
            }.getOrNull() ?: return@map mod
            val old = mod.verdict
            val existingCodes = old?.reasons.orEmpty().map { it.code to it.args["rule"] }.toSet()
            val rules = fresh.reasons.filter {
                it.source == ReasonSource.RULES_DB &&
                    (it.level == Level.BROKEN || it.level == Level.RISKY) &&
                    (it.code to it.args["rule"]) !in existingCodes
            }
            if (rules.isEmpty()) return@map mod
            val newLevel = when {
                rules.any { it.level == Level.BROKEN } -> Level.BROKEN
                old?.level == Level.RISKY -> Level.RISKY
                else -> Level.RISKY
            }
            mod.copy(verdict = CompatVerdict(newLevel, old?.reasons.orEmpty() + rules, (old?.fixes.orEmpty() + fresh.fixes).distinct()))
        }
    }
}
