package com.phonelauncher.content.mods

import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.install.MissingHashException
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultModInstaller @Inject constructor(
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    private val info: ModInfoStore,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ModInstaller {

    private val hashes = Sha1Cache()

    fun scanDir(): File = File(paths.cacheDir, "scan")

    override suspend fun fetch(meta: ModMetadata): File {
        val url = meta.downloadUrl ?: throw IOException("${meta.name} has no download link")
        val name = safeFileName(meta.fileName ?: url.substringAfterLast('/').substringBefore('?'))
        requireHash(meta)
        paths.ensureCreated()
        // Each request gets its own folder: two batches fetching the same file must not install or delete each other's copy.
        val dir = withContext(io) { scanDir().mkdirs(); Files.createTempDirectory(scanDir().toPath(), "f").toFile() }
        return try {
            downloader.download(DownloadRequest(url, File(dir, name).path, meta.sha1, meta.sha512, meta.sizeBytes))
        } catch (e: Throwable) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            throw e
        }
    }

    override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod = withContext(io) {
        val sha1 = verified(cached, meta)
        val name = safeFileName(meta.fileName ?: cached.name)
        val dir = targetDir(meta, instance).apply { mkdirs() }
        val target = File(dir, if (enabled) name else name + DISABLED)
        AtomicFiles.move(cached, target)
        dropFetchDir(cached)
        File(dir, if (enabled) name + DISABLED else name).delete()
        val targetSize = target.length()
        hashes.put(target, sha1, targetSize, target.lastModified())
        info.put(instance.id, mapOf(sha1 to ModInfo(meta, verdict)))
        InstalledMod(fileName = name, enabled = enabled, sha1 = sha1, sizeBytes = targetSize, metadata = meta, verdict = info.load(instance.id)[sha1]?.verdict)
    }

    override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String?): File = withContext(io) {
        require(meta.projectType == ProjectType.DATAPACK) { "Not a data pack: ${meta.name}" }
        val sha1 = verified(cached, meta)
        val target = File(dataPackDir(paths.gameDir(instance.id), into), safeFileName(replacing ?: meta.fileName ?: cached.name))
        if (Files.isSymbolicLink(target.toPath())) throw IOException("${target.name} is a link")
        if (replacing != null && !Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("No data pack $replacing")
        AtomicFiles.move(cached, target)
        dropFetchDir(cached)
        info.put(instance.id, mapOf(sha1 to ModInfo(meta, null)))
        target
    }

    override suspend fun discard(cached: File) = withContext(NonCancellable + io) {
        cached.delete()
        dropFetchDir(cached)
        Unit
    }

    private fun dropFetchDir(moved: File) {
        moved.parentFile?.takeIf { it.parentFile == scanDir() }?.delete()
    }

    /**
     * [into]'s folder, made if missing. A world's is the one the world's data pack page uses. No folder below the game
     * folder is followed through a link, so a pack can't land outside the instance.
     */
    private fun dataPackDir(gameDir: File, into: DataPackFolder): File {
        val relative = when (into) {
            is DataPackFolder.World -> return WorldStore(gameDir).dataPacks(into.folder).folder()
            is DataPackFolder.Global -> {
                require(into.path in DataPackFolder.GLOBAL.values) { "Not a global data pack folder: ${into.path}" }
                into.path
            }
        }
        var dir = Files.createDirectories(gameDir.toPath().toAbsolutePath().normalize())
        for (part in relative.split('/')) {
            dir = dir.resolve(part)
            when {
                Files.isSymbolicLink(dir) -> throw IOException("$relative goes through a link")
                !Files.exists(dir, LinkOption.NOFOLLOW_LINKS) -> Files.createDirectory(dir)
                !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) -> throw IOException("$relative is not a folder")
            }
        }
        return dir.toFile()
    }

    /** Checks [cached] against the hash [meta] gives and returns its SHA-1. */
    private suspend fun verified(cached: File, meta: ModMetadata): String {
        requireHash(meta)
        paths.ensureCreated()
        val sha1 = digest(cached, "SHA-1")
        val expected = meta.sha1
        if (expected != null) {
            if (!expected.equals(sha1, ignoreCase = true)) throw HashMismatchException(cached.name, expected, sha1)
        } else {
            val sha512 = digest(cached, "SHA-512")
            if (!meta.sha512!!.equals(sha512, ignoreCase = true)) throw HashMismatchException(cached.name, meta.sha512!!, sha512)
        }
        return sha1
    }

    override suspend fun packs(instance: Instance, type: ProjectType): List<ModMetadata> = withContext(io) {
        if (type == ProjectType.MOD || type == ProjectType.MODPACK) return@withContext emptyList()
        info.load(instance.id).values.mapNotNull { it.metadata }
            .filter { m ->
                m.projectType == type && m.fileName?.let { name ->
                    val dir = targetDir(m, instance)
                    File(dir, safeFileName(name)).isFile || File(dir, safeFileName(name) + DISABLED).isFile
                } == true
            }
    }

    override suspend fun metadataOf(instance: Instance, sha1s: Collection<String>): Map<String, ModMetadata> = withContext(io) {
        val known = info.load(instance.id)
        sha1s.mapNotNull { sha1 -> known[sha1.lowercase()]?.metadata?.let { sha1 to it } }.toMap()
    }

    /**
     * File names are reported without the `.disabled` suffix; [InstalledMod.enabled] tells the state. A name
     * present both on and off is listed once, as the turned-on file the game loads.
     */
    override suspend fun installed(instance: Instance): List<InstalledMod> = withContext(io) {
        val known = info.load(instance.id)
        val files = paths.modsDir(instance.id).listFiles().orEmpty()
        files.filter { it.isFile && (it.name.endsWith(".jar") || it.name.endsWith(".jar$DISABLED")) }
            .sortedBy { it.name.lowercase() }
            .distinctBy { it.name.removeSuffix(DISABLED) }
            .map { f ->
                val enabled = f.name.endsWith(".jar")
                val size = f.length()
                val modified = f.lastModified()
                val sha1 = hashes.of(f, size, modified)
                val saved = known[sha1]
                InstalledMod(
                    fileName = f.name.removeSuffix(DISABLED),
                    enabled = enabled,
                    sha1 = sha1,
                    sizeBytes = size,
                    metadata = saved?.metadata,
                    verdict = saved?.verdict,
                    modifiedEpochMs = modified.takeIf { it > 0 },
                )
            }
    }

    override suspend fun enabledFileNames(instance: Instance): List<String> = withContext(io) {
        paths.modsDir(instance.id).list().orEmpty().filter { it.endsWith(".jar") }.sorted()
    }

    override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) = withContext(io) {
        val base = safeFileName(fileName.removeSuffix(DISABLED))
        val modsDir = paths.modsDir(instance.id)
        val on = File(modsDir, base)
        val off = File(modsDir, base + DISABLED)
        val (from, to) = if (enabled) off to on else on to off
        if (to.exists() && !from.exists()) return@withContext
        if (!from.exists()) throw IOException("No mod file $base")
        if (!from.renameTo(to)) throw IOException("Could not rename ${from.name}")
    }

    override suspend fun remove(instance: Instance, fileName: String) = withContext(io) {
        val base = safeFileName(fileName.removeSuffix(DISABLED))
        val modsDir = paths.modsDir(instance.id)
        val main = File(modsDir, base)
        listOf(main, File(modsDir, base + DISABLED)).forEach { it.delete() }
        hashes.remove(main)
    }

    override suspend fun saveVerdicts(instance: Instance, verdicts: Map<String, CompatVerdict>) {
        val known = info.load(instance.id)
        info.put(instance.id, verdicts.mapValues { (sha1, v) -> ModInfo(known[sha1.lowercase()]?.metadata, v) })
    }

    override suspend fun saveMetadata(instance: Instance, metadata: Map<String, ModMetadata>) {
        if (metadata.isEmpty()) return
        info.put(instance.id, metadata.mapValues { (_, m) -> ModInfo(m, verdict = null) })
    }

    override suspend fun forgetMetadata(instance: Instance, sha1s: Collection<String>) = info.forget(instance.id, sha1s)

    /** Resource, shader and data packs live next to mods/ in the game folder; modpacks go through the importer. */
    fun targetDir(meta: ModMetadata, instance: Instance): File = when (meta.projectType) {
        null, ProjectType.MOD -> paths.modsDir(instance.id)
        ProjectType.RESOURCEPACK -> File(paths.gameDir(instance.id), "resourcepacks")
        ProjectType.SHADER -> File(paths.gameDir(instance.id), "shaderpacks")
        ProjectType.DATAPACK -> File(paths.gameDir(instance.id), "datapacks")
        ProjectType.MODPACK -> throw IllegalArgumentException("Modpacks are installed by the modpack importer")
    }

    /** A file with no SHA-1 or SHA-512 is refused. */
    private fun requireHash(meta: ModMetadata) {
        if (meta.sha1 == null && meta.sha512 == null) {
            throw MissingHashException("${meta.fileName ?: meta.name} from ${meta.source.name.lowercase()}")
        }
    }

    companion object {
        const val DISABLED = ".disabled"

        /** Names come from remote metadata; never let them leave the target folder. */
        fun safeFileName(name: String): String {
            require(name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != ".." && '\u0000' !in name) {
                "Unsafe file name: $name"
            }
            return name
        }

        fun sha1(file: File): String = digest(file, "SHA-1")

        private fun digest(file: File, algorithm: String): String {
            val digest = MessageDigest.getInstance(algorithm)
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return toHex(digest.digest())
        }

        private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

        private fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX[v ushr 4]
                out[i * 2 + 1] = HEX[v and 0x0F]
            }
            return String(out)
        }
    }
}
