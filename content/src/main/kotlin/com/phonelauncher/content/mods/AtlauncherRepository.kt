package com.phonelauncher.content.mods

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.modpack.AtlConfigs
import com.phonelauncher.content.modpack.AtlPackFile
import com.phonelauncher.content.modpack.AtlauncherFormat
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SearchFilter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ATLauncher's public packs. Its v1 API needs no key but has no search, so the whole list (a few hundred KB) is
 * fetched once and searched here, as Prism does.
 */
@Singleton
class AtlauncherRepository @Inject constructor(
    private val http: ContentHttp,
    private val downloader: Downloader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ModRepository {
    override val source = ModSource.ATLAUNCHER
    override val types = setOf(ProjectType.MODPACK)
    override val assemblesPacks = true
    override val filters = setOf(SearchFilter.GAME_VERSION)

    @Serializable
    internal data class PackList(val data: List<Pack> = emptyList())

    @Serializable
    internal data class Pack(
        val id: Int,
        val name: String,
        val safeName: String,
        val type: String = "public",
        val description: String? = null,
        val versions: List<PackVersion> = emptyList(),
    )

    @Serializable
    internal data class PackVersion(val version: String, val minecraft: String, val published: Long = 0)

    private val lock = Mutex()
    private var packs: List<Pack>? = null
    private var fetchedAt = 0L
    internal var now: () -> Long = System::currentTimeMillis

    private suspend fun packs(): List<Pack> = lock.withLock {
        packs?.takeIf { now() - fetchedAt < LIST_TTL_MS }?.let { return it }
        val all = http.getJson(LIST_URL, PackList.serializer()).data
        val list = withContext(io) {
            all.filter { it.type == "public" && it.versions.isNotEmpty() && isSafe(it) }
                .sortedByDescending { p -> p.versions.maxOf { it.published } }
        }
        packs = list
        fetchedAt = now()
        list
    }

    private fun isSafe(p: Pack) = runCatching { SafePaths.id(p.safeName, "pack name") }.isSuccess

    override suspend fun search(query: ModSearchQuery): ModSearchPage {
        if (query.type != ProjectType.MODPACK) return ModSearchPage(emptyList(), query.offset, 0)
        val words = query.text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val all = packs()
        val found = withContext(io) {
            all.filter { p ->
                val text = (p.name + " " + p.description.orEmpty()).lowercase()
                words.all { it in text } && (query.minecraftVersion == null || p.versions.any { it.minecraft == query.minecraftVersion })
            }
        }
        val page = found.drop(query.offset).take(query.limit).map(::toProject)
        return ModSearchPage(page, query.offset, found.size)
    }

    override suspend fun project(projectId: String): ModProject =
        packs().firstOrNull { it.safeName == projectId }?.let(::toProject) ?: throw IOException("No ATLauncher pack $projectId")

    override suspend fun modpackVersions(projectId: String): List<ModMetadata> {
        val pack = packs().firstOrNull { it.safeName == projectId } ?: throw IOException("No ATLauncher pack $projectId")
        return pack.versions.filter { runCatching { SafePaths.id(it.version, "pack version") }.isSuccess }
            .sortedByDescending { it.published }
            .map { v ->
                ModMetadata(
                    source = source,
                    projectId = pack.safeName,
                    versionId = v.version,
                    name = v.version,
                    version = v.version,
                    gameVersions = listOf(v.minecraft),
                    downloadUrl = AtlauncherFormat.configsUrl(pack.safeName, v.version),
                    projectType = ProjectType.MODPACK,
                    projectTitle = pack.name,
                )
            }
    }

    override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> = emptyList()

    override suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = emptyMap()

    /**
     * The pack file holds the version's Configs.json under a small header, its Configs.zip and the zips the pack wants
     * unpacked into the game folder. The mods themselves are downloaded by the install, like an .mrpack's.
     */
    override suspend fun packFile(version: ModMetadata, dir: File, progress: suspend (Long, Long?) -> Unit): File {
        val safeName = SafePaths.id(version.projectId ?: throw IOException("No pack"), "pack name")
        val number = SafePaths.id(version.versionId ?: throw IOException("No version"), "pack version")
        val pack = packs().firstOrNull { it.safeName == safeName }
        val raw = http.bytes(AtlauncherFormat.configsUrl(safeName, number), MAX_CONFIGS_BYTES).decodeToString()
        val json = ContentJson.parseToJsonElement(raw).jsonObject
        val configs = ContentJson.decodeFromJsonElement(AtlConfigs.serializer(), json)

        val parts = File(dir, "parts").apply { mkdirs() }
        val configsZip = configs.configs?.takeUnless { configs.noConfigs }?.let { c ->
            val sha1 = c.sha1?.lowercase()?.takeIf { it.matches(SHA1) }
            DownloadRequest(AtlauncherFormat.configsZipUrl(safeName, number), File(parts, "Configs.zip").path, sha1 = sha1, sizeBytes = c.filesize)
        }
        val extracts = AtlauncherFormat.extracts(configs).mapIndexed { i, mod ->
            AtlauncherFormat.extractTarget(mod)
            val url = mod.downloadUrl()?.takeIf(::reachable) ?: throw IOException("Extract ${mod.file} isn't on a reachable host")
            val md5 = mod.md5?.lowercase()?.takeIf { it.matches(MD5) } ?: throw IOException("Extract ${mod.file} has no MD5")
            mod to DownloadRequest(url, File(parts, "extract-$i.zip").path, sizeBytes = mod.filesize, md5 = md5)
        }
        val requests = listOfNotNull(configsZip) + extracts.map { it.second }
        if (requests.isNotEmpty()) {
            downloader.downloadAll(requests, parallelism = 2).collect { p -> progress(p.doneBytes, p.totalBytes) }
        }

        val header = AtlPackFile(
            name = pack?.name ?: version.projectTitle ?: safeName,
            safeName = safeName,
            version = number,
            iconUrl = AtlauncherFormat.iconUrl(safeName),
            configs = configs,
        )
        val headerJson = JsonObject(
            ContentJson.encodeToJsonElement(AtlPackFile.serializer(), header).jsonObject + ("configs" to json),
        )
        val target = File(dir, "$safeName-$number.zip")
        withContext(io) {
            AtlauncherFormat.write(
                target,
                headerJson.toString().encodeToByteArray(),
                configsZip?.let { File(it.destPath) },
                extracts.map { (mod, request) -> File(request.destPath) to mod },
            )
            parts.deleteRecursively()
        }
        return target
    }

    private fun reachable(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host in NetworkPolicy.ATLAUNCHER
    }

    private fun toProject(p: Pack) = ModProject(
        source = source,
        projectId = p.safeName,
        slug = p.safeName,
        title = p.name,
        description = p.description.orEmpty(),
        author = null,
        downloads = 0,
        iconUrl = AtlauncherFormat.iconUrl(p.safeName),
        categories = emptyList(),
        loaders = emptySet(),
        gameVersions = p.versions.map { it.minecraft }.distinct(),
    )

    private companion object {
        const val LIST_URL = "https://api.atlauncher.com/v1/packs/full/public"
        const val LIST_TTL_MS = 30 * 60 * 1000L
        const val MAX_CONFIGS_BYTES = 16L * 1024 * 1024
        val SHA1 = Regex("[0-9a-f]{40}")
        val MD5 = Regex("[0-9a-f]{32}")
    }
}
