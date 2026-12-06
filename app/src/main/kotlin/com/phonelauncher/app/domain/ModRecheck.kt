package com.phonelauncher.app.domain

import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import javax.inject.Inject

/**
 * Scans every installed mod jar again for the instance as it is now, after its Minecraft version or loader changed.
 * Files the instance's modpack put there get the phone checks only, as at install.
 */
class ModRecheck @Inject constructor(
    private val mods: ModInstaller,
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val paths: LauncherPaths,
    private val packs: ManagedPacks,
    private val info: ModInfoStore,
) {
    /** Returns how many mods were checked. */
    suspend fun run(instance: Instance): Int = run(instance, contexts.forInstance(instance))

    /**
     * Checks every mod again when the saved verdicts were made under other rules, scanner or setup (see
     * [CompatChecker.stamp]). Returns how many mods were checked, or null when the verdicts are current.
     */
    suspend fun runIfStale(instance: Instance): Int? {
        val ctx = contexts.forInstance(instance)
        val stamp = compat.stamp(ctx) ?: return null
        if (info.compatStamp(instance.id) == stamp) return null
        return run(instance, ctx)
    }

    private suspend fun run(instance: Instance, ctx: CompatContext): Int {
        val dir = paths.modsDir(instance.id)
        val pack = packs.load(instance.id)
        val packFiles = pack?.files?.values?.map { it.lowercase() }?.toSet().orEmpty()
        val gate = Semaphore(PARALLEL)
        val verdicts = coroutineScope {
            ctx.installedMods.map { mod ->
                async {
                    gate.withPermit {
                        val jar = File(dir, mod.fileName).takeIf { it.isFile } ?: File(dir, mod.fileName + DISABLED)
                        val inPack = mod.sha1.lowercase() in packFiles || (pack == null && instance.modpackSource != null)
                        try {
                            mod.sha1 to compat.deep(jar, if (inPack) ctx.copy(modpack = true) else ctx, mod.metadata)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }
        mods.saveVerdicts(instance, verdicts)
        info.setCompatStamp(instance.id, compat.stamp(ctx))
        return verdicts.size
    }

    private companion object {
        const val PARALLEL = 4
        const val DISABLED = ".disabled"
    }
}
