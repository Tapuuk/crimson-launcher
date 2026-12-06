package com.phonelauncher.content.versions

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.minecraft.VersionManifest
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersionInfo
import com.phonelauncher.core.model.VersionRepository
import com.phonelauncher.core.model.VersionType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton

class UnknownVersionException(val id: String) : IllegalArgumentException("Unknown Minecraft version $id")

@Singleton
class MojangVersionRepository @Inject constructor(
    private val http: ContentHttp,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) : VersionRepository {
    private val mutex = Mutex()
    private var manifest: VersionManifest? = null
    private var fetchedAt = 0L
    internal var now: () -> Long = System::currentTimeMillis
    internal var experiments: List<VersionManifest.Entry> = MojangExperiments.versions

    private val cacheFile: File get() = File(paths.cacheDir, "meta/version_manifest_v2.json")

    /** Refetched after [MAX_AGE_MS]; when the network fails, the last copy in memory or on disk is used. */
    suspend fun manifest(): VersionManifest = mutex.withLock {
        val cached = manifest
        if (cached != null && now() - fetchedAt < MAX_AGE_MS) return cached
        val text: String
        val fresh = try {
            text = http.get(Endpoints.MOJANG_MANIFEST)
            withContext(io) { decode(text) }
        } catch (e: IOException) {
            return cached ?: readCache() ?: throw e
        } catch (e: SerializationException) {
            // A wifi login page answers 200 with HTML.
            return cached ?: readCache() ?: throw e
        }
        withContext(io) {
            try {
                AtomicFiles.write(cacheFile, text)
            } catch (_: IOException) {
            }
        }
        manifest = fresh
        fetchedAt = now()
        lists.clear()
        fresh
    }

    private suspend fun readCache(): VersionManifest? = withContext(io) {
        cacheFile.takeIf { it.isFile }?.let { runCatching { decode(it.readText()) }.getOrNull() }
    }

    private fun decode(text: String) = ContentJson.decodeFromString(VersionManifest.serializer(), text)

    suspend fun entry(id: String): VersionManifest.Entry =
        manifest().versions.firstOrNull { it.id == id } ?: experiments.firstOrNull { it.id == id } ?: throw UnknownVersionException(id)

    private val lists = java.util.concurrent.ConcurrentHashMap<Pair<Boolean, Boolean>, Pair<VersionManifest, List<MinecraftVersionInfo>>>()

    override suspend fun minecraftVersions(includeSnapshots: Boolean, includeExperiments: Boolean): List<MinecraftVersionInfo> =
        listFor(manifest(), includeSnapshots, includeExperiments)

    /** The last manifest held in memory or on disk, however old; null when there is none, so the screen can show something while it refreshes. */
    override suspend fun cachedMinecraftVersions(includeSnapshots: Boolean, includeExperiments: Boolean): List<MinecraftVersionInfo>? {
        val m = manifest ?: readCache()?.also { manifest = it } ?: return null
        return listFor(m, includeSnapshots, includeExperiments)
    }

    private suspend fun listFor(m: VersionManifest, includeSnapshots: Boolean, includeExperiments: Boolean): List<MinecraftVersionInfo> {
        val key = includeSnapshots to includeExperiments
        lists[key]?.takeIf { it.first === m }?.let { return it.second }
        val list = withContext(io) { build(m, includeSnapshots, includeExperiments) }
        lists[key] = m to list
        return list
    }

    private fun build(m: VersionManifest, includeSnapshots: Boolean, includeExperiments: Boolean): List<MinecraftVersionInfo> =
        (m.versions + experiments.takeIf { includeExperiments }.orEmpty()).mapNotNull { e ->
            val type = when (e.type) {
                "release" -> VersionType.RELEASE
                "snapshot" -> VersionType.SNAPSHOT
                "old_beta" -> VersionType.OLD_BETA
                "old_alpha" -> VersionType.OLD_ALPHA
                MojangExperiments.TYPE -> VersionType.EXPERIMENT
                else -> return@mapNotNull null
            }
            if (type == VersionType.SNAPSHOT && !includeSnapshots) return@mapNotNull null
            MinecraftVersionInfo(
                id = e.id,
                type = type,
                releaseTimeEpochMs = runCatching { OffsetDateTime.parse(e.releaseTime).toInstant().toEpochMilli() }.getOrDefault(0L),
                url = e.url,
                sha1 = e.sha1,
            )
        }.sortedByDescending { it.releaseTimeEpochMs }

    private class Loaded(val versions: List<String>, val at: Long)

    private val loaderCache = java.util.concurrent.ConcurrentHashMap<String, Loaded>()
    private val mavenCache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<String>, Long>>()

    private fun loaderKey(loader: Loader, mc: String) = "${loader.name}/$mc"

    private fun loaderFile(loader: Loader, mc: String) =
        File(paths.cacheDir, "meta/loader-${loader.name.lowercase()}-${mc.replace(Regex("[^A-Za-z0-9._-]"), "_")}.txt")

    override suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String> {
        if (loader == Loader.VANILLA) return emptyList()
        val key = loaderKey(loader, minecraftVersion)
        loaderCache[key]?.takeIf { now() - it.at < MAX_AGE_MS }?.let { return it.versions }
        return withContext(io) {
            val fresh = try {
                when (loader) {
                    Loader.FABRIC -> fabricLike("${Endpoints.FABRIC_META}/versions/loader", minecraftVersion)
                    Loader.QUILT -> fabricLike("${Endpoints.QUILT_META}/versions/loader", minecraftVersion)
                    else -> forgeLike(loader, minecraftVersion)
                }
            } catch (e: IOException) {
                return@withContext loaderCache[key]?.versions ?: readLoaderFile(loader, minecraftVersion) ?: throw e
            } catch (e: SerializationException) {
                return@withContext loaderCache[key]?.versions ?: readLoaderFile(loader, minecraftVersion) ?: throw e
            }
            if (fresh.isEmpty()) {
                // A list that was there doesn't vanish, so an empty answer is the site's trouble and must not hide it.
                val known = loaderCache[key]?.versions?.takeIf { it.isNotEmpty() }
                    ?: readLoaderFile(loader, minecraftVersion)?.takeIf { it.isNotEmpty() }
                if (known != null) return@withContext known
            }
            loaderCache[key] = Loaded(fresh, now())
            writeLoaderFile(loader, minecraftVersion, fresh)
            fresh
        }
    }

    /** The last list for this loader and game version held in memory or on disk, however old; null when there is none. */
    override suspend fun cachedLoaderVersions(loader: Loader, minecraftVersion: String): List<String>? {
        if (loader == Loader.VANILLA) return emptyList()
        loaderCache[loaderKey(loader, minecraftVersion)]?.let { return it.versions }
        val onDisk = withContext(io) { readLoaderFile(loader, minecraftVersion) } ?: return null
        loaderCache.putIfAbsent(loaderKey(loader, minecraftVersion), Loaded(onDisk, 0L))
        return onDisk
    }

    private fun readLoaderFile(loader: Loader, mc: String): List<String>? =
        loaderFile(loader, mc).takeIf { it.isFile }?.let { runCatching { it.readLines().filter(String::isNotBlank) }.getOrNull() }

    private fun writeLoaderFile(loader: Loader, mc: String, versions: List<String>) {
        try {
            AtomicFiles.write(loaderFile(loader, mc), versions.joinToString("\n"))
        } catch (_: IOException) {
        }
    }

    companion object {
        const val MAX_AGE_MS = 10 * 60 * 1000L
    }

    @Serializable
    private data class LoaderEntry(val loader: LoaderVersion)

    @Serializable
    private data class LoaderVersion(val version: String, val stable: Boolean? = null)

    private suspend fun fabricLike(base: String, mc: String): List<String> {
        val url = base.toHttpUrl().newBuilder().addPathSegment(mc).build().toString()
        val text = http.getOrNull(url) ?: return emptyList()
        val entries = ContentJson.decodeFromString<List<LoaderEntry>>(text)
        return LoaderVersionOrder.newestFirst(entries.map { it.loader.version })
    }

    private suspend fun forgeLike(loader: Loader, mc: String): List<String> {
        val prefix = ForgeArtifacts.versionPrefix(loader, mc) ?: return emptyList()
        val url = ForgeArtifacts.metadataUrl(loader, mc)
        val all = mavenCache[url]?.takeIf { now() - it.second < MAX_AGE_MS }?.first
            ?: (http.getOrNull(url)?.let(::parseMaven) ?: return emptyList()).also { mavenCache[url] = it to now() }
        val versions = all.filter { it.startsWith(prefix) }.map { ForgeArtifacts.shortVersion(loader, mc, it) }
        return LoaderVersionOrder.newestFirst(versions)
    }

    private fun parseMaven(body: String): List<String> {
        if ("<metadata" !in body) throw SerializationException("Not maven metadata")
        return ForgeArtifacts.parseVersions(body)
    }
}
