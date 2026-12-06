package com.phonelauncher.content.install

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.content.profile.ProfileBuilder
import com.phonelauncher.content.profile.ProfileInputs
import com.phonelauncher.content.versions.Endpoints
import com.phonelauncher.content.versions.LoaderVersionOrder
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Fabric and Quilt publish a ready launch profile, so no installer runs. */
@Singleton
class FabricLikeInstaller @Inject constructor(
    private val http: ContentHttp,
    private val versions: MojangVersionRepository,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun profileUrl(loader: Loader, mc: String, loaderVersion: String): String {
        val base = when (loader) {
            Loader.FABRIC -> Endpoints.FABRIC_META
            Loader.QUILT -> Endpoints.QUILT_META
            else -> throw IllegalArgumentException("$loader is not Fabric-like")
        }
        return "$base/versions/loader".toHttpUrl().newBuilder()
            .addPathSegment(mc).addPathSegment(loaderVersion).addPathSegments("profile/json").build().toString()
    }

    suspend fun install(instance: Instance, vanilla: VanillaInstaller.Installed, sink: ProgressSink): LaunchProfile {
        sink.step(InstallStep.LOADER)
        val mc = instance.minecraftVersion
        val loaderVersion = instance.loaderVersion
            ?: LoaderVersionOrder.preferred(versions.loaderVersions(instance.loader, mc))
            ?: throw NoLoaderVersionException(instance.loader, mc)

        val child = sink.retrying(InstallStep.LOADER) {
            val text = http.get(profileUrl(instance.loader, mc, loaderVersion))
            val child = ContentJson.decodeFromString(VersionJson.serializer(), text)
            val id = SafePaths.id(child.id, "loader version id")
            withContext(io) { AtomicFiles.write(File(paths.versionsDir, "$id/$id.json"), text) }

            val (libs, _) = Libraries.select(child.libraries)
            sink.expect(InstallStep.LOADER, libs.count { it.url != null })
            sink.download(InstallStep.LOADER, http.libraryRequests(libs, paths.librariesDir))
            child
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
                libraryFile = { libraryFile(paths.librariesDir, it) },
            ),
        )
    }
}
