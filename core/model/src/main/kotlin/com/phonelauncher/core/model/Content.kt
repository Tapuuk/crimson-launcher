package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class InstallProgress(
    val stepCode: String,
    val step: String,
    val doneBytes: Long,
    val totalBytes: Long?,
    val doneFiles: Int,
    val totalFiles: Int?,
    val finished: Boolean = false,
    val error: String? = null,
    val failure: InstallFailure? = null,
)

/** What went wrong in an install and how far it got, for the error screen and the notification. */
@Serializable
data class InstallFailure(
    val kind: FailureKind,
    val host: String? = null,
    /** How many times the step was tried before giving up. */
    val attempts: Int = 1,
    val stepCode: String? = null,
    val stepText: String? = null,
    val doneFiles: Int = 0,
    val totalFiles: Int? = null,
    val doneBytes: Long = 0,
    val httpCode: Int? = null,
    /** True when running the install again picks up where it stopped. */
    val resumable: Boolean = false,
)

@Serializable
enum class FailureKind { TIMEOUT, UNREACHABLE, DNS, TLS, RESET, SERVER, GONE, SPACE, DAMAGED, BLOCKED, OTHER }

interface VersionRepository {
    suspend fun minecraftVersions(includeSnapshots: Boolean = false, includeExperiments: Boolean = false): List<MinecraftVersionInfo>
    suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String>

    /** The last list known without the network (memory or disk), however old; null when none, so a screen can show it while it refreshes. */
    suspend fun cachedMinecraftVersions(includeSnapshots: Boolean = false, includeExperiments: Boolean = false): List<MinecraftVersionInfo>? = null

    /** Like [cachedMinecraftVersions], for [loader]'s versions on [minecraftVersion]. */
    suspend fun cachedLoaderVersions(loader: Loader, minecraftVersion: String): List<String>? = null
}

interface InstanceInstaller {
    /** Downloads the game, libraries, assets and loader for the instance; resumable and hash-checked. */
    fun install(instance: Instance): Flow<InstallProgress>
}

@Serializable
enum class ProjectType { MOD, MODPACK, RESOURCEPACK, SHADER, DATAPACK }

@Serializable
enum class SearchSort { RELEVANCE, DOWNLOADS, FOLLOWS, NEWEST, UPDATED }

/** A site's own category: [id] is what a search filters on, [name] what the user reads. */
@Serializable
data class ContentCategory(val id: String, val name: String)

@Serializable
data class ModSearchQuery(
    val text: String,
    val type: ProjectType = ProjectType.MOD,
    val minecraftVersion: String?,
    val loader: Loader?,
    val categories: List<String> = emptyList(),
    val sort: SearchSort = SearchSort.RELEVANCE,
    val offset: Int = 0,
    val limit: Int = 20,
)

@Serializable
data class ModProject(
    val source: ModSource,
    val projectId: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String?,
    val downloads: Long,
    val iconUrl: String?,
    val categories: List<String>,
    val loaders: Set<Loader>,
    val gameVersions: List<String>,
    /** Dependencies of the project's newest version, when the search gives them. */
    val dependencies: List<ModDependency> = emptyList(),
)

/** The search options a site offers beyond its text box. */
enum class SearchFilter { SORT, CATEGORIES, GAME_VERSION, LOADER }

@Serializable
data class ModSearchPage(val hits: List<ModProject>, val offset: Int, val totalHits: Int)

interface ModRepository {
    val source: ModSource
    suspend fun search(query: ModSearchQuery): ModSearchPage
    suspend fun project(projectId: String): ModProject

    /** Versions that fit the instance's Minecraft version and loader, newest first. */
    suspend fun versions(projectId: String, instance: Instance): List<ModMetadata>

    /** Like [versions] for a project known to be [type], which a site may list under another type too. */
    suspend fun versions(projectId: String, instance: Instance, type: ProjectType): List<ModMetadata> =
        versions(projectId, instance).map { it.copy(projectType = type) }

    /** Every version of a modpack, newest first; modpacks aren't installed into an instance. */
    suspend fun modpackVersions(projectId: String): List<ModMetadata> = emptyList()

    /** The project types this site lists. */
    val types: Set<ProjectType> get() = ProjectType.entries.toSet()

    val filters: Set<SearchFilter> get() = SearchFilter.entries.toSet()

    /** The site has no single pack file per version, so [packFile] puts one together; otherwise the version's [ModMetadata.downloadUrl] is the pack. */
    val assemblesPacks: Boolean get() = false

    /** Fetches [version]'s files into [dir] and returns one pack file the importer reads, reporting bytes done and the total when known. */
    suspend fun packFile(version: ModMetadata, dir: File, progress: suspend (done: Long, total: Long?) -> Unit): File =
        throw UnsupportedOperationException("$source has a pack file per version")

    /** Cached categories already loaded for [type], or empty when none are in memory yet. */
    fun cachedCategories(type: ProjectType): List<ContentCategory> = emptyList()

    suspend fun categories(type: ProjectType): List<ContentCategory> = emptyList()

    /** Newer versions for installed files, keyed by the installed file's SHA-1. */
    suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata>

    /**
     * Like [updates], but a file only moves to a build for the loaders its own version lists, never to the instance's loader:
     * a Fabric jar run through Connector stays a Fabric jar. The Minecraft version is always the instance's.
     */
    suspend fun updatesKeepingLoader(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = emptyMap()

    /** Like [updates] for files of [type]; a site lists resource and shader packs under other loaders than mods. */
    suspend fun updates(sha1s: List<String>, instance: Instance, type: ProjectType): Map<String, ModMetadata> =
        if (type == ProjectType.MOD) updates(sha1s, instance) else emptyMap()
}

/** Where a data pack goes inside an instance's game folder. */
sealed interface DataPackFolder {
    /** The `datapacks` folder of the world in `saves/<folder>`. */
    data class World(val folder: String) : DataPackFolder

    /** A folder that a global data pack mod loads into every world; [path] is one of [GLOBAL]'s. */
    data class Global(val path: String) : DataPackFolder

    companion object {
        /** Mod id to the folder, relative to the game folder, that the mod loads into every world. */
        val GLOBAL: Map<String, String> = mapOf(
            "paxi" to "config/paxi/datapacks",
            "globalpacks" to "datapacks",
            "global-datapack" to "datapacks",
        )
    }
}

interface ModInstaller {
    /** Downloads into the scan cache and verifies the hash; does not install. */
    suspend fun fetch(meta: ModMetadata): File

    /** Deletes a file returned by [fetch] and its per-fetch folder when empty. */
    suspend fun discard(cached: File) {
        cached.delete()
    }

    /**
     * [verdict] is the scan of [cached], kept as the installed mod's verdict. With [enabled] false the file lands
     * as `<name>.disabled`, so it is never on, even for a moment.
     */
    suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict? = null, enabled: Boolean = true): InstalledMod

    /**
     * Puts a data pack into [into] inside the instance's game folder, and returns the file. With [replacing], the file
     * of that name in [into] (`.disabled` included) gets the new contents and keeps its name.
     */
    suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String? = null): File
    suspend fun installed(instance: Instance): List<InstalledMod>

    /** Resource, shader or data packs the launcher put into the instance whose files are still there. */
    suspend fun packs(instance: Instance, type: ProjectType): List<ModMetadata> = emptyList()

    /** What the launcher saved about the files it put into the instance, by their SHA-1; files it didn't put there are left out. */
    suspend fun metadataOf(instance: Instance, sha1s: Collection<String>): Map<String, ModMetadata> = emptyMap()

    /** File names of the turned-on mods, without reading the files. */
    suspend fun enabledFileNames(instance: Instance): List<String> = installed(instance).filter { it.enabled }.map { it.fileName }
    suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean)
    suspend fun remove(instance: Instance, fileName: String)

    /** Replaces the saved verdicts of installed files, keyed by SHA-1, e.g. after the Minecraft version or loader changed. */
    suspend fun saveVerdicts(instance: Instance, verdicts: Map<String, CompatVerdict>) {}

    /** Saves or updates metadata of installed files, keyed by SHA-1; existing verdicts stay. */
    suspend fun saveMetadata(instance: Instance, metadata: Map<String, ModMetadata>) {}

    /** Prism's Reset update metadata: drops what's known about where these files came from; verdicts stay. */
    suspend fun forgetMetadata(instance: Instance, sha1s: Collection<String>) {}
}

@Serializable
data class ModpackEntry(
    val meta: ModMetadata,
    val path: String,
    val verdict: CompatVerdict = CompatVerdict.UNKNOWN,
    /** The launcher can't download this file itself (the author allows browser downloads only); install skips it. */
    val blocked: Boolean = false,
    /** The pack marks this file optional: it starts unticked, and unticked it installs turned off. */
    val optional: Boolean = false,
    /** An optional file the pack leaves out unless the user picks it. */
    val offByDefault: Boolean = false,
    /** The pack says whether this optional file starts picked (ATLauncher's "selected"), so [offByDefault] decides. */
    val packSetsDefault: Boolean = false,
    /** The pack's own file isn't on Modrinth; this is the same mod at the same version number, uploaded there as another file. */
    val differentBuild: Boolean = false,
    /** Names of the pack files that need this mod. The pack doesn't have it; the launcher added it from Modrinth. */
    val addedFor: List<String> = emptyList(),
)

@Serializable
data class ModpackPlan(
    val name: String,
    val version: String?,
    val minecraftVersion: String,
    val loader: Loader,
    val loaderVersion: String?,
    val entries: List<ModpackEntry>,
    /** Files under overrides/ copied as-is into the game folder. */
    val overrideFiles: Int,
    /** The pack's own icon from Modrinth, when the pack file could be matched to its project. */
    val iconUrl: String? = null,
    /**
     * Memory and Java arguments a Prism or MultiMC instance sets for itself. The installer doesn't apply them;
     * the caller puts what fits the phone into the install's settings.
     */
    val settings: InstanceSettings = InstanceSettings(),
    /** Java arguments the pack set that were left out of [settings] because they can't work on a phone. */
    val droppedJvmArgs: List<String> = emptyList(),
    /** The pack's own Modrinth project, when the file could be matched to it. */
    val project: PackProject? = null,
    /** Files the pack lists only on CurseForge's CDN (or as CurseForge-only in a Prism zip) that Modrinth doesn't hold with the same hash; they can't be installed, so they are listed by name. */
    val notAvailable: List<String> = emptyList(),
) {
    fun count(level: Level): Int = entries.count { it.verdict.level == level }
}

@Serializable
data class PackProject(val source: ModSource, val id: String)

interface ModpackImporter {
    /** Reads a .mrpack and checks every mod in parallel; installs nothing. */
    fun inspect(pack: File, device: DeviceProfile): Flow<ModpackInspection>

    /**
     * Installs the plan minus [skip] (file paths) as a new instance. On a cancel, [cancelledByUser] says whether the
     * pack is dropped; a stop by the system keeps the downloaded files for the next run.
     */
    fun install(
        plan: ModpackPlan,
        pack: File,
        skip: Set<String>,
        config: InstanceSettings,
        cancelledByUser: () -> Boolean = { true },
    ): Flow<ModpackInstallProgress>
}

@Serializable
data class ModpackInstallProgress(
    val progress: InstallProgress,
    /** The new instance once it exists; null before that, and on the failure event after the instance was deleted. */
    val instanceId: String? = null,
    /** Names of pack files left out because their download site no longer has them. */
    val gone: List<String> = emptyList(),
)

@Serializable
sealed interface ModpackInspection {
    @Serializable data class Checking(val done: Int, val total: Int) : ModpackInspection
    @Serializable data class Ready(val plan: ModpackPlan) : ModpackInspection
    @Serializable data class Failed(val message: String, val code: String? = null) : ModpackInspection
}
