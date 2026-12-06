package com.phonelauncher.content.install

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.ResolvedLibrary
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.content.profile.ProfileBuilder
import com.phonelauncher.content.profile.ProfileInputs
import com.phonelauncher.content.versions.ForgeArtifacts
import com.phonelauncher.content.versions.LoaderVersionOrder
import com.phonelauncher.content.versions.MavenMirrors
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** Forge and NeoForge: download the official installer, let the engine run it, then read what it installed. */
@Singleton
class ForgeLikeInstaller @Inject constructor(
    private val http: ContentHttp,
    private val versions: MojangVersionRepository,
    private val downloader: Downloader,
    private val engine: Engine,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun installerFile(url: String) = File(paths.cacheDir, "installers/${SafePaths.id(url.substringAfterLast('/'), "installer name")}")

    suspend fun install(instance: Instance, vanilla: VanillaInstaller.Installed, sink: ProgressSink): LaunchProfile {
        sink.step(InstallStep.LOADER)
        val mc = instance.minecraftVersion
        val loaderVersion = instance.loaderVersion
            ?: LoaderVersionOrder.preferred(versions.loaderVersions(instance.loader, mc))
            ?: throw NoLoaderVersionException(instance.loader, mc)

        val url = ForgeArtifacts.installerUrl(instance.loader, mc, loaderVersion)
        val jar = sink.retrying(InstallStep.LOADER) {
            val mirrors = MavenMirrors.of(url)
            val found = http.mavenHash(url, mirrors)
            // The installer runs on the phone, so it is only used with a checksum.
            val sha1 = found.sha1 ?: throw found.unreachable ?: MissingHashException(url)
            downloader.download(DownloadRequest(url, installerFile(url).path, sha1 = sha1, mirrors = mirrors))
        }
        val versionId = SafePaths.id(withContext(io) { installedVersionId(jar) }, "installer version id")

        sink.step(InstallStep.LOADER_INSTALLER)
        val log = ArrayDeque<String>()
        engine.runLoaderInstaller(instance, jar) { line ->
            synchronized(log) {
                log.addLast(line)
                if (log.size > LOG_TAIL) log.removeFirst()
            }
        }.getOrElse {
            if (it is CancellationException) throw it
            throw LoaderInstallerException(instance.loader, it, synchronized(log) { log.toList() })
        }

        val installedJson = File(paths.versionsDir, "$versionId/$versionId.json")
        val child = withContext(io) {
            if (!installedJson.isFile) throw LoaderFilesMissingException(listOf("versions/$versionId/$versionId.json"))
            ContentJson.decodeFromString(VersionJson.serializer(), installedJson.readText())
        }

        val fileFor: (ResolvedLibrary) -> File = { lib -> libraryFile(paths.librariesDir, lib) }
        val (libs, _) = Libraries.select(child.libraries)
        val missing = withContext(io) { libs.filter { !fileFor(it).isFile } }
        val (downloadable, generated) = missing.partition { it.url != null }
        if (generated.isNotEmpty()) throw LoaderFilesMissingException(generated.map { it.name })
        sink.retrying(InstallStep.LOADER) {
            sink.expect(InstallStep.LOADER, downloadable.size)
            sink.download(InstallStep.LOADER, http.libraryRequests(downloadable, paths.librariesDir))
        }

        return ProfileBuilder.build(
            ProfileInputs(
                vanilla = vanilla.json,
                loaderJson = child,
                loader = instance.loader,
                loaderVersion = loaderVersion,
                clientJar = vanilla.clientJar,
                libraryDirectory = paths.librariesDir,
                assetsRoot = paths.assetsDir,
                gameAssets = vanilla.gameAssets,
                libraryFile = fileFor,
            ),
        )
    }

    companion object {
        private const val LOG_TAIL = 30

        /** The version id the installer will create, read from the jar without running it. */
        fun installedVersionId(jar: File): String = try {
            ZipFile(jar).use { zip ->
                zip.getEntry("version.json")?.let { entry ->
                    val json = zip.getInputStream(entry).bufferedReader().readText()
                    return ContentJson.decodeFromString(VersionJson.serializer(), json).id
                }
                val profile = zip.getEntry("install_profile.json")?.let { entry ->
                    ContentJson.parseToJsonElement(zip.getInputStream(entry).bufferedReader().readText()).jsonObject
                } ?: throw BadInstallerException("${jar.name} has no version.json or install_profile.json")
                legacyId(profile) ?: throw BadInstallerException("${jar.name}: no version id in install_profile.json")
            }
        } catch (e: java.util.zip.ZipException) {
            throw BadInstallerException("${jar.name} is not a jar: ${e.message}")
        }

        private fun legacyId(profile: JsonObject): String? =
            (profile["versionInfo"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                ?: profile["version"]?.jsonPrimitive?.contentOrNull
    }
}
