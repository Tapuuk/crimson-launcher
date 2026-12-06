package com.phonelauncher.app.ui.instance.packs

import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.UpdateJournal
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Prism's update check for packs: Modrinth by each pack zip's SHA-1. Only zips are offered. Folders and locked packs are never looked up.
 */
class PackUpdates(
    private val modrinth: ModRepository,
    private val installer: ModInstaller,
    private val io: CoroutineDispatcher,
) {
    /** The SHA-1 of each pack zip in [dir], by file name; folders have none. */
    suspend fun hashes(dir: File, fileNames: Collection<String>): Map<String, String> = withContext(io) {
        fileNames.mapNotNull { name -> PackFiles.fileOf(dir, name)?.takeIf { it.isFile }?.let { name to DefaultModInstaller.sha1(it) } }.toMap()
    }

    /** Newer versions by pack file name. [lockKey] gives a pack's lock key from its metadata and SHA-1. */
    suspend fun check(instance: Instance, kind: ContentKind, dir: File, packs: List<PackRow>, locked: Set<String>): Map<String, ModMetadata> {
        val sha1s = hashes(dir, packs.map { it.pack.fileName })
        val wanted = packs.filter { r -> sha1s[r.pack.fileName]?.let { lockKey(r.meta, it) !in locked } == true }
        val bySha1 = modrinth.updates(wanted.mapNotNull { sha1s[it.pack.fileName] }, instance, kind.projectType)
        val found = wanted.mapNotNull { r -> bySha1[sha1s.getValue(r.pack.fileName)]?.let { r.pack.fileName to it } }.toMap()
        val byName = wanted.associateBy { it.pack.fileName }
        return found
            .filterValues { it.fileName?.endsWith(".zip", ignoreCase = true) == true }
            .mapValues { (name, meta) ->
                val r = byName.getValue(name)
                meta.copy(projectType = kind.projectType, projectTitle = meta.projectTitle ?: r.meta?.projectTitle, iconUrl = meta.iconUrl ?: r.meta?.iconUrl)
            }
    }

    /**
     * Downloads [meta] and puts it in place of [fileName], on or off as that pack is now. A resource pack the game
     * has active, or the shader loader runs, stays so under its new name. A data pack keeps its file name, since a
     * world's level.dat keeps its load order and in-game on/off by name; it goes into [dataPackFolder]. Returns the
     * new file name.
     */
    suspend fun update(
        instance: Instance,
        kind: ContentKind,
        dir: File,
        gameDir: File,
        fileName: String,
        meta: ModMetadata,
        dataPackFolder: DataPackFolder? = null,
    ): String {
        val cached = installer.fetch(meta)
        try {
            return withContext(NonCancellable) {
                val old = withContext(io) { PackFiles.fileOf(dir, fileName) } ?: throw IOException("$fileName is gone")
                if (kind == ContentKind.DATA_PACKS) {
                    val into = dataPackFolder ?: throw IllegalArgumentException("No data pack folder")
                    installer.installDataPack(cached, meta.copy(projectType = kind.projectType), instance, into, replacing = old.name)
                    return@withContext fileName
                }
                val enabled = !old.name.endsWith(PackFiles.DISABLED)
                val journal = withContext(io) { UpdateJournal.record(gameDir, dir, cached, fileName) }
                val installed = installer.install(cached, meta.copy(projectType = kind.projectType), instance, null, enabled)
                withContext(io) {
                    if (installed.fileName != fileName) {
                        listOf(File(dir, fileName), File(dir, fileName + PackFiles.DISABLED)).forEach { it.deleteRecursively() }
                        pointAt(gameDir, kind.folder, fileName, installed.fileName)
                    }
                    journal.delete()
                }
                installed.fileName
            }
        } finally {
            withContext(NonCancellable + io) { if (cached.exists()) cached.delete() }
        }
    }

    companion object {
        /** Like a mod's: the project when known, so a lock survives an update; else the file's hash. */
        fun lockKey(meta: ModMetadata?, sha1: String): String = meta?.projectId ?: sha1

        /**
         * Finishes mod and pack updates the process was killed in the middle of: the old file goes, and a resource or
         * shader pack the game had chosen stays chosen under its new name.
         */
        fun finishInterrupted(gameDir: File) = UpdateJournal.finish(gameDir) { folder, from, to -> pointAt(gameDir, folder, from, to) }

        private fun pointAt(gameDir: File, folder: String, from: String, to: String) {
            if (folder == ContentKind.RESOURCE_PACKS.folder) OptionsTxt.rename(gameDir, from, to)
            if (folder == ContentKind.SHADER_PACKS.folder) ShaderConfig.rename(gameDir, from, to)
        }
    }
}
