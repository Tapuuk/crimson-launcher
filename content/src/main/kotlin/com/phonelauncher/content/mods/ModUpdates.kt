package com.phonelauncher.content.mods

import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface ModUpdateResult {
    data class Updated(val mod: InstalledMod) : ModUpdateResult

    /** The new file's scan says it won't work; the old file stays. */
    data class WontWork(val verdict: CompatVerdict) : ModUpdateResult
}

/** Prism's "Check for updates" and "Update": Modrinth by the file's SHA-1. Locked mods are never looked up. */
class ModUpdates(
    private val modrinth: ModRepository,
    private val installer: ModInstaller,
    private val paths: LauncherPaths,
    private val io: CoroutineDispatcher,
) {
    /** Newer versions by installed file name. */
    suspend fun check(instance: Instance, mods: List<InstalledMod>, locked: Set<String>): Map<String, ModMetadata> {
        val open = mods.filter { it.lockKey !in locked }
        val bySha1 = modrinth.updates(open.map { it.sha1 }, instance)
        return open.mapNotNull { m -> bySha1[m.sha1]?.let { m.fileName to it.withTitleOf(m) } }.toMap()
    }

    /**
     * Downloads [meta], scans it with [scan], and puts it in place of [old], keeping the on/off state the old file
     * has on disk now. A file the scan says won't work is kept out unless [force]. Once the new file starts going
     * in, leaving the page doesn't stop it halfway: the old file is removed only after the new one is in place.
     */
    suspend fun update(
        instance: Instance,
        old: InstalledMod,
        meta: ModMetadata,
        scan: suspend (File) -> CompatVerdict,
        force: Boolean = false,
    ): ModUpdateResult {
        val cached = installer.fetch(meta)
        try {
            val verdict = scan(cached)
            if (!force && verdict.level == Level.BROKEN) return ModUpdateResult.WontWork(verdict)
            return withContext(NonCancellable) {
                val enabled = withContext(io) { enabledOnDisk(instance, old.fileName) }
                    ?: installer.installed(instance).firstOrNull { it.fileName == old.fileName }?.enabled
                    ?: throw IOException("${old.fileName} is gone")
                val journal = withContext(io) { UpdateJournal.record(paths.gameDir(instance.id), paths.modsDir(instance.id), cached, old.fileName) }
                val mod = installer.install(cached, meta.withTitleOf(old), instance, verdict, enabled)
                if (mod.fileName != old.fileName) installer.remove(instance, old.fileName)
                withContext(io) { journal.delete() }
                ModUpdateResult.Updated(mod)
            }
        } finally {
            withContext(NonCancellable + io) { if (cached.exists()) cached.delete() }
        }
    }

    /** True when the file is on, false when it is `.disabled`, null when neither is there. */
    private fun enabledOnDisk(instance: Instance, fileName: String): Boolean? {
        val dir = paths.modsDir(instance.id)
        return when {
            File(dir, fileName).isFile -> true
            File(dir, fileName + DefaultModInstaller.DISABLED).isFile -> false
            else -> null
        }
    }

    private fun ModMetadata.withTitleOf(old: InstalledMod) =
        copy(projectTitle = projectTitle ?: old.metadata?.projectTitle, iconUrl = iconUrl ?: old.metadata?.iconUrl)
}
