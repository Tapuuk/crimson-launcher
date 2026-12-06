package com.phonelauncher.content.install

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.minecraft.AssetIndex
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.LoggingFile
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.content.minecraft.VersionManifest
import com.phonelauncher.content.versions.Endpoints
import com.phonelauncher.content.versions.MojangExperiments
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** Downloads one Minecraft version into the shared versions, libraries and assets folders. */
@Singleton
class VanillaInstaller @Inject constructor(
    private val versions: MojangVersionRepository,
    private val http: ContentHttp,
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** [loggingArgs] are the JVM arguments that configure the game's log4j, put first in the profile. */
    data class Installed(val json: VersionJson, val clientJar: File, val gameAssets: File, val loggingArgs: List<String> = emptyList())

    fun versionJsonFile(id: String) = SafePaths.id(id, "Minecraft version").let { File(paths.versionsDir, "$it/$it.json") }

    suspend fun install(instanceId: String, mc: String, sink: ProgressSink): Installed {
        sink.step(InstallStep.VERSION_INFO)
        val jsonFile = versionJsonFile(mc)
        val json = sink.retrying(InstallStep.VERSION_INFO) {
            val entry = versions.entry(mc)
            if (entry.type == MojangExperiments.TYPE) {
                downloadExperiment(entry, jsonFile)
            } else {
                downloader.download(DownloadRequest(entry.url, jsonFile.path, sha1 = SafePaths.sha1(entry.sha1, "version JSON hash")))
            }
            withContext(io) { ContentJson.decodeFromString(VersionJson.serializer(), jsonFile.readText()) }
        }

        val clientJar = File(paths.versionsDir, "$mc/$mc.jar")
        val client = json.downloads?.get("client") ?: error("$mc has no client download")
        val (libs, _) = Libraries.select(json.libraries)
        val logging = loggingConfig(json)
        sink.retrying(InstallStep.GAME_FILES) {
            val requests = buildList {
                val clientSha1 = client.sha1 ?: throw MissingHashException("$mc client jar")
                add(DownloadRequest(mojangDataUrl(client.url ?: error("$mc client has no url")), clientJar.path, sha1 = clientSha1, sizeBytes = client.size))
                addAll(http.libraryRequests(libs, paths.librariesDir))
                logging?.let { add(it.first) }
            }
            sink.download(InstallStep.GAME_FILES, requests)
        }

        val gameAssets = installAssets(instanceId, json, sink)
        val noLookups = log4jVersion(json)?.let { it >= LOG4J_NO_LOOKUPS_FLAG } == true
        return Installed(json, clientJar, gameAssets, listOfNotNull(logging?.second, NO_LOOKUPS.takeIf { noLookups }))
    }

    /**
     * Mojang's log config from the version JSON, as the official launcher passes it. It is the Log4Shell fix
     * for log4j older than 2.10, which ignores `-Dlog4j2.formatMsgNoLookups`. On 1.12 to 1.16.5 (log4j 2.8.1)
     * the JSON's client-1.12.xml asks for a console layout that log4j 2.8.1 doesn't have, and the default it
     * falls back to still runs lookups, so those versions get Mojang's log4j2_112-116.xml instead.
     */
    private fun loggingConfig(json: VersionJson): Pair<DownloadRequest, String>? {
        val client = json.logging?.client ?: return null
        val listed = client.file ?: return null
        val old = log4jVersion(json)?.let { it < LOG4J_NO_LOOKUPS_FLAG } == true
        val file = if (old && listed.id == CLIENT_112) LOG4J_112_116 else listed
        val argument = client.argument ?: return null
        val target = File(paths.assetsDir, "log_configs/${SafePaths.id(file.id, "logging config id")}")
        val request = DownloadRequest(
            mojangDataUrl(file.url),
            target.path,
            sha1 = SafePaths.sha1(file.sha1, "logging config hash"),
            sizeBytes = file.size,
        )
        return request to argument.replace("\${path}", target.absolutePath)
    }

    /** An experiment ships as a zip with its version JSON inside, next to macOS metadata on some. */
    private suspend fun downloadExperiment(entry: VersionManifest.Entry, jsonFile: File) {
        val zip = File(paths.cacheDir, "experiments/${SafePaths.id(entry.id, "Minecraft version")}.zip")
        downloader.download(DownloadRequest(entry.url, zip.path, sha1 = SafePaths.sha1(entry.sha1, "experiment zip hash")))
        withContext(io) {
            val bytes = ZipFile(zip).use { z ->
                val json = z.entries().asSequence().firstOrNull { e ->
                    val name = e.name.substringAfterLast('/')
                    !e.isDirectory && name.endsWith(".json") && !name.startsWith("._") && !e.name.startsWith("__MACOSX/")
                } ?: error("${entry.id} zip has no version JSON")
                z.getInputStream(json).use { it.readBytes() }
            }
            AtomicFiles.write(jsonFile, bytes)
            zip.delete()
        }
    }

    /** Old JSONs still point at launcher.mojang.com, which the network guard blocks; piston-data serves the same objects. */
    private fun mojangDataUrl(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: throw UnsafePathException("download url", url)
        if (parsed.host != "launcher.mojang.com") return url
        return parsed.newBuilder().host("piston-data.mojang.com").build().toString()
    }

    companion object {
        const val NO_LOOKUPS = "-Dlog4j2.formatMsgNoLookups=true"
        private const val CLIENT_112 = "client-1.12.xml"
        private val LOG4J_NO_LOOKUPS_FLAG = Log4jVersion(2, 10)

        /** Mojang's Log4Shell config for third-party launchers running 1.12 to 1.16.5. */
        val LOG4J_112_116 = LoggingFile(
            id = "log4j2_112-116.xml",
            sha1 = "02937d122c86ce73319ef9975b58896fc1b491d1",
            size = 1131,
            url = "https://piston-data.mojang.com/v1/objects/02937d122c86ce73319ef9975b58896fc1b491d1/log4j2_112-116.xml",
        )

        /** The log4j-core version the game ships, as major and minor; "2.0-beta9" is 2.0. */
        fun log4jVersion(json: VersionJson): Log4jVersion? {
            val version = json.libraries.firstNotNullOfOrNull { lib ->
                lib.name.split(':').takeIf { it.size >= 3 && it[0] == "org.apache.logging.log4j" && it[1] == "log4j-core" }?.get(2)
            } ?: return null
            val parts = version.split('.', '-')
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
            return Log4jVersion(major, parts.getOrNull(1)?.toIntOrNull() ?: 0)
        }
    }

    data class Log4jVersion(val major: Int, val minor: Int) : Comparable<Log4jVersion> {
        override fun compareTo(other: Log4jVersion) = compareValuesBy(this, other, { it.major }, { it.minor })
    }

    private suspend fun installAssets(instanceId: String, json: VersionJson, sink: ProgressSink): File {
        val ref = json.assetIndex ?: return paths.assetsDir
        val indexId = SafePaths.id(ref.id, "asset index id")
        val indexFile = File(paths.assetsDir, "indexes/$indexId.json")
        sink.step(InstallStep.ASSETS)
        val index = sink.retrying(InstallStep.ASSETS) {
            downloader.download(DownloadRequest(ref.url, indexFile.path, sha1 = SafePaths.sha1(ref.sha1, "asset index hash"), sizeBytes = ref.size))
            val index = withContext(io) { ContentJson.decodeFromString(AssetIndex.serializer(), indexFile.readText()) }
            index.objects.values.forEach { SafePaths.sha1(it.hash, "asset hash") }

            val requests = index.objects.values.distinctBy { it.hash }.map { obj ->
                val sub = "${obj.hash.take(2)}/${obj.hash}"
                DownloadRequest("${Endpoints.ASSETS}/$sub", objectFile(obj.hash).path, sha1 = obj.hash, sizeBytes = obj.size)
            }
            sink.download(InstallStep.ASSETS, requests, parallelism = 16)
            index
        }

        val gameAssets = when {
            index.mapToResources -> File(paths.gameDir(instanceId), "resources")
            index.virtual -> File(paths.assetsDir, "virtual/$indexId")
            else -> return paths.assetsDir
        }
        val copies = index.objects.map { (name, obj) -> SafePaths.resolve(gameAssets, name, "asset name") to obj }
        withContext(io) {
            copies.forEach { (target, obj) ->
                if (!target.isFile || target.length() != obj.size) AtomicFiles.copy(objectFile(obj.hash), target)
            }
        }
        return gameAssets
    }

    private fun objectFile(hash: String) = File(paths.assetsDir, "objects/${hash.take(2)}/$hash")
}
