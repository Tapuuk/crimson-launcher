package com.phonelauncher.content.modpack

import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The modpack an instance was installed from, kept so the Modpack page can show and update it. */
@Serializable
data class ManagedPack(
    val source: ModSource,
    val name: String,
    val version: String? = null,
    val projectId: String? = null,
    val versionId: String? = null,
    /** Every file the pack put in the game folder, path to SHA-1, so an update can tell them from files the user added. */
    val files: Map<String, String> = emptyMap(),
    /** Pack files the user left out, by path and by project, so an update leaves them out too. */
    val skipped: Set<String> = emptySet(),
    val skippedProjects: Set<String> = emptySet(),
    /** Pack files left out because they won't run on this phone; each update checks them again. */
    val broken: Set<String> = emptySet(),
    val brokenProjects: Set<String> = emptySet(),
    /** Recorded `.disabled` paths that were the user's choice, not the pack's, as in a Prism instance. */
    val userOff: Set<String> = emptySet(),
    /** Recorded files that may be the user's: an update never deletes one, and replaces one only while it's unchanged. */
    val userFiles: Set<String> = emptySet(),
    /** Pack mods the user replaced with a copy of their own: project id to the SHA-1 of the pack's copy they replaced. */
    val replaced: Map<String, String> = emptyMap(),
    /**
     * 1 for records from before [userOff] and [userFiles], whose [files] can hold files that aren't the pack's; 2 for
     * Prism records whose owners came from the zip alone; 3 once the owners are known.
     */
    val format: Int = 1,
) {
    val hasLeftOut get() = skipped.isNotEmpty() || skippedProjects.isNotEmpty() || broken.isNotEmpty() || brokenProjects.isNotEmpty()
}

/** One published version of a managed pack, newest first in [ManagedPacks.versions]. */
data class PackVersion(
    val id: String,
    val name: String,
    val versionNumber: String?,
    val type: String?,
    val published: String?,
    val gameVersions: List<String>,
    val loaders: List<String>,
    val changelog: String?,
)

/** Reads and writes `<instancesDir>/<id>/modpack.json`, and lists a Modrinth pack's versions. */
@Singleton
class ManagedPacks @Inject constructor(
    private val paths: LauncherPaths,
    private val modrinth: ModrinthApi,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun file(instanceId: String): File = File(File(paths.instancesDir, instanceId), FILE_NAME)

    suspend fun load(instanceId: String): ManagedPack? = withContext(io) {
        val f = file(instanceId)
        if (!f.isFile) return@withContext null
        runCatching { ContentJson.decodeFromString(ManagedPack.serializer(), f.readText()) }.getOrNull()
    }

    suspend fun save(instanceId: String, pack: ManagedPack) = withContext(io) {
        AtomicFiles.write(file(instanceId), ContentJson.encodeToString(ManagedPack.serializer(), pack))
    }

    /** Forgets what the user and the compat check left out, so the next update installs it. */
    suspend fun bringBackLeftOut(instanceId: String) {
        val pack = load(instanceId) ?: return
        save(instanceId, pack.copy(skipped = emptySet(), skippedProjects = emptySet(), broken = emptySet(), brokenProjects = emptySet()))
    }

    /** Versions of the pack's Modrinth project, newest first; empty when the pack isn't a known Modrinth project. */
    suspend fun versions(pack: ManagedPack): List<PackVersion> {
        val project = pack.projectId?.takeIf { pack.source == ModSource.MODRINTH } ?: return emptyList()
        return modrinth.projectVersions(project, null, null)
            .filter { v -> v.files.any { it.filename.endsWith(".mrpack") } }
            .sortedByDescending { it.datePublished.orEmpty() }
            .map { v ->
                PackVersion(
                    id = v.id,
                    name = v.name ?: v.versionNumber ?: v.id,
                    versionNumber = v.versionNumber,
                    type = v.versionType,
                    published = v.datePublished,
                    gameVersions = v.gameVersions,
                    loaders = v.loaders,
                    changelog = v.changelog,
                )
            }
    }

    companion object {
        const val FILE_NAME = "modpack.json"
        const val FORMAT = 3
    }
}
