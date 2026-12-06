package com.phonelauncher.content.mods

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.modpack.TechnicFormat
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Technic's pack list. Its API needs no key, only the current launcher build number. A pack installs when Technic
 * itself hosts it (its Solder server and mod mirror) or its zip sits on a host the launcher already reaches; the
 * others keep their files on sites the network guard doesn't allow and show as browser downloads.
 */
@Singleton
class TechnicRepository @Inject constructor(
    private val http: ContentHttp,
    private val downloader: Downloader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ModRepository {
    override val source = ModSource.TECHNIC
    override val types = setOf(ProjectType.MODPACK)
    override val assemblesPacks = true
    override val filters = emptySet<SearchFilter>()

    @Serializable
    internal data class LauncherVersion(val build: Int)

    @Serializable
    internal data class SearchResponse(val modpacks: List<Hit> = emptyList())

    @Serializable
    internal data class Hit(val name: String, val slug: String, val iconUrl: String? = null)

    @Serializable
    internal data class Icon(val url: String? = null)

    @Serializable
    internal data class PackInfo(
        val name: String,
        val displayName: String? = null,
        val user: String? = null,
        val url: String? = null,
        val platformUrl: String? = null,
        val minecraft: String? = null,
        val installs: Long = 0,
        val description: String? = null,
        val version: String? = null,
        val icon: Icon? = null,
        val solder: String? = null,
    )

    @Serializable
    internal data class SolderPack(val recommended: String? = null, val latest: String? = null, val builds: List<String> = emptyList())

    @Serializable
    internal data class SolderBuild(val minecraft: String? = null, val mods: List<SolderMod> = emptyList())

    @Serializable
    internal data class SolderMod(val name: String, val version: String? = null, val md5: String? = null, val url: String, val filesize: Long? = null)

    private val lock = Mutex()
    private var build: Int? = null

    private suspend fun build(): Int = lock.withLock {
        build ?: http.getJson(LAUNCHER_VERSION_URL, LauncherVersion.serializer()).build.also { build = it }
    }

    override suspend fun search(query: ModSearchQuery): ModSearchPage {
        if (query.type != ProjectType.MODPACK || query.offset > 0) return ModSearchPage(emptyList(), query.offset, query.offset)
        val text = query.text.trim()
        val url = API.toHttpUrl().newBuilder()
            .addPathSegment(if (text.isEmpty()) "trending" else "search")
            .addQueryParameter("build", build().toString())
            .apply { if (text.isNotEmpty()) addQueryParameter("q", text) }
            .build().toString()
        val hits = http.getJson(url, SearchResponse.serializer()).modpacks
            .filter { isSlug(it.slug) }
            .distinctBy { it.slug }
            .map { h ->
                ModProject(
                    source = source, projectId = h.slug, slug = h.slug, title = h.name, description = "", author = null,
                    downloads = 0, iconUrl = h.iconUrl, categories = emptyList(), loaders = emptySet(), gameVersions = emptyList(),
                )
            }
        return ModSearchPage(hits, 0, hits.size)
    }

    private suspend fun info(slug: String): PackInfo {
        val url = API.toHttpUrl().newBuilder().addPathSegment("modpack").addPathSegment(SafePaths.id(slug, "Technic pack"))
            .addQueryParameter("build", build().toString()).build().toString()
        return http.getJson(url, PackInfo.serializer())
    }

    override suspend fun project(projectId: String): ModProject = info(projectId).let { p ->
        ModProject(
            source = source,
            projectId = projectId,
            slug = projectId,
            title = p.displayName ?: p.name,
            description = p.description.orEmpty(),
            author = p.user,
            downloads = p.installs,
            iconUrl = p.icon?.url,
            categories = emptyList(),
            loaders = emptySet(),
            gameVersions = listOfNotNull(p.minecraft),
        )
    }

    /** A Solder pack lists its builds, recommended first; a zip pack has only its current one. */
    override suspend fun modpackVersions(projectId: String): List<ModMetadata> {
        val p = info(projectId)
        val title = p.displayName ?: p.name
        val solder = p.solder?.takeIf { it.isNotBlank() }
        fun version(number: String, url: String?, game: String?) = ModMetadata(
            source = source, projectId = projectId, versionId = number, name = number, version = number,
            gameVersions = listOfNotNull(game), downloadUrl = url, projectType = ProjectType.MODPACK, projectTitle = title,
            websiteUrl = p.platformUrl?.takeIf { it.startsWith("https://") },
        )
        if (solder != null) {
            val base = solder.trimEnd('/') + "/"
            if (!reachable(base)) return listOfNotNull(p.version?.let { version(it, null, null) })
            val pack = http.getJson("${base}modpack/${SafePaths.id(projectId, "Technic pack")}", SolderPack.serializer())
            val builds = (listOfNotNull(pack.recommended) + pack.builds.reversed()).distinct().filter(::isSlug)
            return builds.map { version(it, "${base}modpack/$projectId/$it", null) }
        }
        val zip = p.url?.takeIf { reachable(it) }
        return listOf(version(p.version ?: "1", zip, p.minecraft))
    }

    override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> = emptyList()

    override suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = emptyMap()

    /** A zip pack is the pack file as it is; a Solder build's mod zips are put together into one. */
    override suspend fun packFile(version: ModMetadata, dir: File, progress: suspend (Long, Long?) -> Unit): File {
        val url = version.downloadUrl?.takeIf(::reachable) ?: throw IOException("Technic pack ${version.projectId} isn't on a reachable host")
        val target = File(dir, fileName(version.projectTitle ?: version.projectId.orEmpty()))
        val parsed = url.toHttpUrl()
        if (parsed.host !in NetworkPolicy.TECHNIC || "modpack" !in parsed.pathSegments) {
            downloader.downloadAll(listOf(DownloadRequest(url, target.path)), parallelism = 1).collect { p -> progress(p.doneBytes, p.totalBytes) }
            return target
        }
        val build = http.getJson(url, SolderBuild.serializer())
        val parts = File(dir, "parts").apply { mkdirs() }
        val requests = build.mods.mapIndexed { i, m ->
            if (!reachable(m.url)) throw IOException("Solder mod ${m.name} isn't on a reachable host")
            val md5 = m.md5?.lowercase()?.takeIf { it.matches(MD5) } ?: throw IOException("Solder mod ${m.name} has no MD5")
            DownloadRequest(m.url, File(parts, "%04d.zip".format(i)).path, sizeBytes = m.filesize?.takeIf { it > 0 }, md5 = md5)
        }
        downloader.downloadAll(requests, parallelism = 4).collect { p -> progress(p.doneBytes, p.totalBytes) }
        withContext(io) {
            TechnicFormat.merge(target, requests.map { File(it.destPath) })
            parts.deleteRecursively()
        }
        return target
    }

    private fun reachable(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host in NetworkPolicy.ALLOWED
    }

    private fun isSlug(value: String) = runCatching { SafePaths.id(value, "Technic pack") }.isSuccess

    /** The importer names a Technic instance after its zip. */
    private fun fileName(title: String) = title.replace(Regex("[^A-Za-z0-9 ._+()-]"), "_").trim().ifBlank { "Technic pack" } + ".zip"

    private companion object {
        const val API = "https://api.technicpack.net"
        const val LAUNCHER_VERSION_URL = "$API/launcher/version/stable4"
        val MD5 = Regex("[0-9a-f]{32}")
    }
}
