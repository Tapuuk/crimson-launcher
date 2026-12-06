package com.phonelauncher.content.install

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.profile.ProfileBuilder
import com.phonelauncher.content.profile.ProfileInputs
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Installs vanilla, then the loader, then writes the launch profile and marks the instance installed.
 * The stored instance takes [instance]'s Minecraft version and loader only once that succeeds, so a version
 * change that fails leaves the instance as it was. Every file is checked against its hash, so running it
 * again on an installed instance repairs it (Prism's "Download all").
 * Failures end the flow with one event whose [InstallProgress.error] is set and whose stepCode starts with ERROR_.
 */
@Singleton
class DefaultInstanceInstaller @Inject constructor(
    private val vanilla: VanillaInstaller,
    private val fabricLike: FabricLikeInstaller,
    private val forgeLike: ForgeLikeInstaller,
    private val store: LaunchProfileStore,
    private val instances: InstanceRepository,
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) : InstanceInstaller {

    override fun install(instance: Instance): Flow<InstallProgress> = channelFlow {
        val sink = ProgressSink(downloader) { send(it) }
        try {
            paths.ensureCreated()
            val base = vanilla.install(instance.id, instance.minecraftVersion, sink)
            val built = when (instance.loader) {
                Loader.VANILLA -> ProfileBuilder.build(
                    ProfileInputs(
                        vanilla = base.json,
                        loaderJson = null,
                        loader = Loader.VANILLA,
                        loaderVersion = null,
                        clientJar = base.clientJar,
                        libraryDirectory = paths.librariesDir,
                        assetsRoot = paths.assetsDir,
                        gameAssets = base.gameAssets,
                        libraryFile = { File(paths.librariesDir, it.path) },
                    ),
                )
                Loader.FABRIC, Loader.QUILT -> fabricLike.install(instance, base, sink)
                Loader.FORGE, Loader.NEOFORGE -> forgeLike.install(instance, base, sink)
            }
            val profile = built.copy(jvmArgs = base.loggingArgs + built.jvmArgs.filter { it !in base.loggingArgs })
            sink.step(InstallStep.SAVING)
            // The profile and the record change together, so a cancel here can't leave one on the new version.
            withContext(NonCancellable) {
                store.save(instance.id, profile)
                val current = instances.get(instance.id) ?: instance
                val pinned = current.settings.runtimeOverride.takeIf { current.minecraftVersion != instance.minecraftVersion }
                instances.update(
                    current.copy(
                        minecraftVersion = instance.minecraftVersion,
                        loader = instance.loader,
                        loaderVersion = if (instance.loader == Loader.VANILLA) null else profile.loaderVersion ?: instance.loaderVersion,
                        javaMajorVersion = profile.javaMajorVersion,
                        installed = true,
                        // A pinned Java too old for the version moved to would stop the game from starting.
                        settings = if (pinned != null && pinned < profile.javaMajorVersion) current.settings.copy(runtimeOverride = null) else current.settings,
                    ),
                )
            }
            sink.step(InstallStep.DONE, finished = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(e.toFailure(sink))
        }
    }.flowOn(io)
}
