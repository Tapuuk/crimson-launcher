package com.phonelauncher.content.install

import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.ResolvedLibrary
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.profile.ProfileBuilder
import com.phonelauncher.content.profile.ProfileInputs
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LaunchPreparer
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Lwjgl3ify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** An lwjgl3ify jar and the version JSON its relauncher would start the game with. */
data class Lwjgl3ifyJar(val jar: File, val json: VersionJson) {
    /** The lwjgl3ify version, read from the forgePatches library the JSON names. */
    val version: String? get() = json.libraries.map { it.name.split(':') }
        .firstOrNull { it.size >= 4 && it[1] == Lwjgl3ify.MOD_ID && it[3] == "forgePatches" }?.get(2)
}

class Lwjgl3ifyJavaTooOldException(version: String?, needed: Int, override: Int) :
    InstallException(
        "ERROR_LWJGL3IFY_JAVA",
        "lwjgl3ify ${version.orEmpty()} needs Java $needed or newer, and this instance is set to Java $override. Set its Java to Automatic or $needed.",
        "lwjgl3ify $version needs Java $needed, runtime override is $override",
    )

class TwoLwjgl3ifyJarsException(names: List<String>) :
    InstallException("ERROR_TWO_LWJGL3IFY", "There are two lwjgl3ify mods. Remove one.", "lwjgl3ify jars in mods: $names")

/**
 * Before a 1.7.10 Forge launch: with lwjgl3ify 2 or newer in mods/, swaps the launch profile for one built from the jar's own
 * version JSON and runs it on the Java [Lwjgl3ify.java] picks; without it, puts the installed Forge profile back. A runtime
 * override older than that version needs stops the launch with a message saying so.
 */
@Singleton
class Lwjgl3ifyProfiles @Inject constructor(
    private val store: LaunchProfileStore,
    private val instances: InstanceRepository,
    private val http: ContentHttp,
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) : LaunchPreparer {

    override suspend fun prepare(instance: Instance): Instance = withContext(io) {
        if (!Lwjgl3ify.appliesTo(instance)) return@withContext instance
        val current = store.load(instance.id) ?: return@withContext instance
        val found = find(paths.modsDir(instance.id))
        if (found == null) {
            val base = store.restore(instance.id) ?: return@withContext instance
            return@withContext withJava(instance, base.javaMajorVersion)
        }
        val requested = found.json.javaVersion?.majorVersion
        val needed = Lwjgl3ify.minJava(found.version, requested)
        val override = (instances.get(instance.id) ?: instance).settings.runtimeOverride
        if (override != null && override < needed) throw Lwjgl3ifyJavaTooOldException(found.version, needed, override)
        val base = store.loadBase(instance.id) ?: current
        val profile = profile(found, base)
        fetchLibraries(found)
        when {
            profile == current -> {}
            isSwapped(base) -> store.save(instance.id, profile)
            else -> store.swap(instance.id, base, profile)
        }
        withJava(instance, profile.javaMajorVersion)
    }

    private suspend fun withJava(instance: Instance, major: Int): Instance {
        val current = instances.get(instance.id) ?: instance
        if (current.javaMajorVersion == major) return current
        return current.copy(javaMajorVersion = major).also { instances.update(it) }
    }

    private suspend fun fetchLibraries(found: Lwjgl3ifyJar) {
        val (libs, _) = Libraries.select(found.json.libraries)
        val missing = libs.filter { !libraryFile(paths.librariesDir, it).isFile }
        val (bundled, rest) = missing.partition(::isForgePatches)
        bundled.forEach { extractForgePatches(found.jar, it) }
        val (downloadable, unreachable) = rest.partition { it.url != null }
        if (unreachable.isNotEmpty()) throw LoaderFilesMissingException(unreachable.map { it.name })
        downloader.downloadAll(http.libraryRequests(downloadable, paths.librariesDir)).collect()
    }

    /**
     * The jar carries its forgePatches library, so it never comes from the GTNH Maven. lwjgl3ify 2's JSON gives it no hash;
     * then the copy inside the jar is used as is, since the jar was checked when it was installed or is the user's own file.
     */
    private fun extractForgePatches(jar: File, lib: ResolvedLibrary) {
        val expected = lib.sha1
        val target = libraryFile(paths.librariesDir, lib)
        val bytes = ZipFile(jar).use { zip ->
            val entry = zip.getEntry(FORGE_PATCHES) ?: throw LoaderFilesMissingException(listOf(lib.name))
            val digest = MessageDigest.getInstance("SHA-1")
            val data = DigestInputStream(zip.getInputStream(entry), digest).use { it.readBytes() }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (expected != null && !actual.equals(expected, ignoreCase = true)) throw HashMismatchException(target.name, expected, actual)
            data
        }
        AtomicFiles.write(target, bytes)
    }

    private fun isForgePatches(lib: ResolvedLibrary) =
        lib.coordinate.artifact == Lwjgl3ify.MOD_ID && lib.coordinate.classifier == "forgePatches"

    companion object {
        const val VERSION_JSON = "me/eigenraven/lwjgl3ify/relauncher/version.json"
        const val FORGE_PATCHES = "me/eigenraven/lwjgl3ify/relauncher/forgePatches.zip"

        /** The enabled lwjgl3ify jar in [modsDir]; lwjgl3ify 1 has no version JSON and is left to plain Forge. */
        fun find(modsDir: File): Lwjgl3ifyJar? {
            val found = modsDir.listFiles { f ->
                f.isFile && f.name.endsWith(".jar", ignoreCase = true) && f.name.contains(Lwjgl3ify.MOD_ID, ignoreCase = true)
            }.orEmpty().sortedBy { it.name }.mapNotNull(::read)
            if (found.size > 1) throw TwoLwjgl3ifyJarsException(found.map { it.jar.name })
            return found.firstOrNull()
        }

        fun read(jar: File): Lwjgl3ifyJar? = try {
            ZipFile(jar).use { zip ->
                zip.getEntry(VERSION_JSON)?.let { entry ->
                    val text = zip.getInputStream(entry).bufferedReader().readText()
                    Lwjgl3ifyJar(jar, ContentJson.decodeFromString(VersionJson.serializer(), text))
                }
            }
        } catch (_: ZipException) {
            null
        }

        fun isSwapped(profile: LaunchProfile) = profile.id.contains(Lwjgl3ify.MOD_ID, ignoreCase = true)

        /**
         * The profile lwjgl3ify's relauncher would start, on the files [base] already installed: the same client jar,
         * assets and log config, on the Java [Lwjgl3ify.java] picks.
         */
        fun profile(found: Lwjgl3ifyJar, base: LaunchProfile): LaunchProfile {
            val json = found.json
            val librariesDir = File(base.libraryDirectory)
            val built = ProfileBuilder.build(
                ProfileInputs(
                    vanilla = json,
                    loaderJson = null,
                    loader = base.loader,
                    loaderVersion = base.loaderVersion,
                    clientJar = File(base.clientJar),
                    libraryDirectory = librariesDir,
                    assetsRoot = File(base.assetsRoot),
                    gameAssets = File(base.gameAssets),
                    libraryFile = { libraryFile(librariesDir, it) },
                ),
            )
            val logging = base.jvmArgs.filter { it.startsWith("-Dlog4j") }
            return built.copy(
                id = if (isSwapped(built)) built.id else "${built.id}-${Lwjgl3ify.MOD_ID}",
                minecraftVersion = base.minecraftVersion,
                javaMajorVersion = Lwjgl3ify.java(found.version, json.javaVersion?.majorVersion),
                jvmArgs = logging + built.jvmArgs.filter { it !in logging },
            )
        }
    }
}
