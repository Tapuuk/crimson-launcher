package com.phonelauncher.content.export

import com.phonelauncher.content.mods.UpdateJournal
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.modpack.MmcComponent
import com.phonelauncher.content.modpack.MmcPack
import com.phonelauncher.content.modpack.PackLoaders
import com.phonelauncher.content.modpack.PrismFormat
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.storage.InstanceRepositoryImpl
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

enum class ExportFormat { PRISM, MODRINTH }

enum class ModListFormat { MARKDOWN, HTML, TEXT, JSON, CSV }

/** A top-level file or folder of the game folder the user can leave out of an export. */
data class ExportItem(val name: String, val directory: Boolean, val sizeBytes: Long)

data class ExportOptions(
    val format: ExportFormat,
    val name: String,
    val version: String = "1.0.0",
    val summary: String = "",
    /** Top-level names from [InstanceExporter.items] to put in the export. */
    val include: Set<String>,
    /** Modrinth: a disabled mod the site knows is listed as optional instead of left as a `.disabled` file. */
    val disabledOptional: Boolean = true,
)

/** [referenced] files are listed for download from Modrinth; [bundled] are copied into the file. */
data class ExportResult(val referenced: Int, val bundled: Int, val lookupFailed: Boolean = false)

/**
 * Writes an instance as a Prism zip or a Modrinth .mrpack, and its mod list as text.
 * Only the game folder is read: the launcher's own files there are left out, and nothing from the
 * account store can be reached. Symbolic links are skipped, so nothing outside the folder gets in.
 */
@Singleton
class InstanceExporter @Inject constructor(
    private val paths: LauncherPaths,
    private val modInfo: ModInfoStore,
    private val modrinth: ModrinthApi,
    private val managedPacks: ManagedPacks,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun items(instance: Instance): List<ExportItem> = withContext(io) {
        paths.gameDir(instance.id).listFiles().orEmpty()
            .filter { exportable(it) }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .map { ExportItem(it.name, it.isDirectory, sizeOf(it)) }
    }

    suspend fun export(instance: Instance, options: ExportOptions, out: File, onProgress: suspend (Int, Int) -> Unit = { _, _ -> }): ExportResult =
        withContext(io) {
            val files = collect(instance, options.include)
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".part")
            try {
                val result = ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                    when (options.format) {
                        ExportFormat.PRISM -> prism(instance, options, files, zip, onProgress)
                        ExportFormat.MODRINTH -> mrpack(instance, options, files, zip, onProgress)
                    }
                }
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                }
                result
            } finally {
                tmp.delete()
            }
        }

    suspend fun modList(instance: Instance, format: ModListFormat): String = withContext(io) {
        val known = modInfo.load(instance.id)
        val rows = paths.modsDir(instance.id).listFiles().orEmpty()
            .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && (it.name.endsWith(".jar") || it.name.endsWith(".jar$DISABLED")) }
            .map { f ->
                val meta = known[hex(f, "SHA-1")]?.metadata
                val fileName = f.name.removeSuffix(DISABLED)
                ModRow(meta?.name ?: fileName.removeSuffix(".jar"), meta?.version, meta?.let(::pageUrl), fileName)
            }
            .sortedBy { it.name.lowercase() }
        when (format) {
            ModListFormat.MARKDOWN -> rows.joinToString("\n") { r ->
                buildString {
                    append("- ")
                    append(if (r.url != null) "[${mdEscape(r.name)}](${r.url})" else mdEscape(r.name))
                    r.version?.let { append(" [${mdEscape(it)}]") }
                    append(" (${mdEscape(r.fileName)})")
                }
            }
            ModListFormat.TEXT -> rows.joinToString("\n") { r ->
                buildString {
                    append(r.name)
                    r.url?.let { append(" ($it)") }
                    r.version?.let { append(" [$it]") }
                    append(" (${r.fileName})")
                }
            }
            ModListFormat.HTML -> buildString {
                append("<html><body><ul>\n")
                rows.forEach { r ->
                    append("<li>")
                    if (r.url != null) append("<a href=\"").append(html(r.url)).append("\">").append(html(r.name)).append("</a>") else append(html(r.name))
                    r.version?.let { append(" [").append(html(it)).append("]") }
                    append(" (").append(html(r.fileName)).append(")</li>\n")
                }
                append("</ul></body></html>")
            }
            ModListFormat.JSON -> PrettyJson.encodeToString(
                JsonArray.serializer(),
                buildJsonArray {
                    rows.forEach { r ->
                        add(
                            buildJsonObject {
                                put("name", r.name)
                                r.url?.let { put("url", it) }
                                r.version?.let { put("version", it) }
                                put("filename", r.fileName)
                            },
                        )
                    }
                },
            )
            ModListFormat.CSV -> (listOf("name,url,version,filename") + rows.map { r ->
                listOf(r.name, r.url.orEmpty(), r.version.orEmpty(), r.fileName).joinToString(",", transform = ::csv)
            }).joinToString("\n")
        } + "\n"
    }

    private data class ModRow(val name: String, val version: String?, val url: String?, val fileName: String)

    private fun pageUrl(meta: com.phonelauncher.core.model.ModMetadata): String? {
        val id = meta.projectId ?: return null
        return when (meta.source) {
            ModSource.MODRINTH -> "https://modrinth.com/project/$id"
            ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> null
        }
    }

    private suspend fun prism(instance: Instance, options: ExportOptions, files: List<GameFile>, zip: ZipOutputStream, onProgress: suspend (Int, Int) -> Unit): ExportResult {
        val icon = iconFile(instance)
        val managed = managedPacks.load(instance.id)
        val iconKey = icon?.let { ICON_KEY } ?: instance.icon.takeIf { !InstanceIcon.isFile(it) && PrismFormat.isBuiltInIcon(it) }
        zip.text(PrismFormat.INSTANCE_CFG, instanceCfg(instance, options.name.ifBlank { instance.name }, iconKey, managed))
        zip.text(PrismFormat.MMC_PACK, ContentJson.encodeToString(MmcPack.serializer(), MmcPack(components = components(instance))))
        icon?.let { zip.file("$ICON_KEY.${it.extension.lowercase()}", it) }
        files.forEachIndexed { i, f ->
            zip.file(".minecraft/${f.path}", f.file)
            onProgress(i + 1, files.size)
        }
        return ExportResult(referenced = 0, bundled = files.size)
    }

    private fun instanceCfg(instance: Instance, name: String, iconKey: String?, managed: ManagedPack?): String = buildString {
        appendLine("[General]")
        appendLine("ConfigVersion=1.2")
        appendLine("InstanceType=OneSix")
        appendLine("name=${PrismFormat.escape(name)}")
        appendLine("${PrismFormat.ICON_KEY}=${iconKey ?: "default"}")
        PrismFormat.settingsCfg(instance.settings).forEach(::appendLine)
        if (instance.playTimeMs > 0) appendLine("${PrismFormat.TOTAL_TIME_PLAYED}=${instance.playTimeMs / 1000}")
        instance.lastPlayedEpochMs?.let { appendLine("${PrismFormat.LAST_LAUNCH_TIME}=$it") }
        if (managed != null) {
            appendLine("ManagedPack=true")
            appendLine("ManagedPackType=modrinth")
            appendLine("ManagedPackID=${PrismFormat.escape(managed.projectId.orEmpty())}")
            appendLine("ManagedPackVersionID=${PrismFormat.escape(managed.versionId.orEmpty())}")
            appendLine("ManagedPackName=${PrismFormat.escape(managed.name)}")
            appendLine("ManagedPackVersionName=${PrismFormat.escape(managed.version.orEmpty())}")
        }
    }

    /** Prism adds LWJGL from its own metadata; intermediary is listed because Fabric and Quilt need it and Prism won't add it at launch. */
    private fun components(instance: Instance): List<MmcComponent> = buildList {
        add(MmcComponent(PrismFormat.MINECRAFT_UID, instance.minecraftVersion, important = true))
        if (instance.loader == Loader.FABRIC || instance.loader == Loader.QUILT) {
            add(MmcComponent(PrismFormat.INTERMEDIARY_UID, instance.minecraftVersion, dependencyOnly = true))
        }
        PrismFormat.loaderUid(instance.loader)?.let { add(MmcComponent(it, instance.loaderVersion)) }
    }

    private suspend fun mrpack(instance: Instance, options: ExportOptions, files: List<GameFile>, zip: ZipOutputStream, onProgress: suspend (Int, Int) -> Unit): ExportResult {
        val candidates = files.filter { isPackFile(it.path, MRPACK_FOLDERS) }
        val hashed = candidates.associateWith { Hashes(hex(it.file, "SHA-1"), hex(it.file, "SHA-512")) }
        var lookupFailed = false
        val versions = try {
            modrinth.versionsForHashes(hashed.values.map { it.sha512 }.distinct(), "sha512")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            lookupFailed = true
            emptyMap()
        }
        val referenced = HashSet<String>()
        val indexFiles = buildJsonArray {
            for ((f, h) in hashed) {
                val remote = versions[h.sha512]?.files?.firstOrNull { it.hashes["sha512"]?.lowercase() == h.sha512 } ?: continue
                if (!mrpackHost(remote.url)) continue
                val disabled = f.path.endsWith(DISABLED)
                val optional = disabled && options.disabledOptional
                referenced += f.path
                add(
                    buildJsonObject {
                        put("path", if (optional) f.path.removeSuffix(DISABLED) else f.path)
                        putJsonObject("hashes") {
                            put("sha1", h.sha1)
                            put("sha512", h.sha512)
                        }
                        putJsonObject("env") {
                            put("client", if (optional) "optional" else "required")
                            put("server", if (optional) "optional" else "required")
                        }
                        putJsonArray("downloads") { add(JsonPrimitive(remote.url)) }
                        put("fileSize", f.file.length())
                    },
                )
            }
        }
        val index = buildJsonObject {
            put("formatVersion", 1)
            put("game", "minecraft")
            put("versionId", options.version.ifBlank { "1.0.0" })
            put("name", options.name.ifBlank { instance.name })
            options.summary.takeIf { it.isNotBlank() }?.let { put("summary", it) }
            put("files", indexFiles)
            putJsonObject("dependencies") {
                put("minecraft", instance.minecraftVersion)
                PackLoaders.mrpackKey(instance.loader)?.let { key -> instance.loaderVersion?.let { put(key, it) } }
            }
        }
        zip.text(MRPACK_INDEX, index.toString())
        val bundled = files.filter { it.path !in referenced }
        bundled.forEachIndexed { i, f ->
            zip.file("overrides/${f.path}", f.file)
            onProgress(i + 1, bundled.size)
        }
        return ExportResult(referenced.size, bundled.size, lookupFailed)
    }

    private data class GameFile(val path: String, val file: File)

    private data class Hashes(val sha1: String, val sha512: String)

    private suspend fun collect(instance: Instance, include: Set<String>): List<GameFile> {
        val root = paths.gameDir(instance.id)
        val out = ArrayList<GameFile>()
        for (top in root.listFiles().orEmpty().filter { it.name in include && exportable(it) }.sortedBy { it.name }) {
            walk(top) { f ->
                currentCoroutineContext().ensureActive()
                out += GameFile(f.relativeTo(root).invariantSeparatorsPath, f)
            }
        }
        return out
    }

    private suspend fun walk(file: File, onFile: suspend (File) -> Unit) {
        if (Files.isSymbolicLink(file.toPath())) return
        when {
            file.isDirectory -> file.listFiles().orEmpty().sortedBy { it.name }.forEach { walk(it, onFile) }
            file.isFile -> onFile(file)
        }
    }

    private fun sizeOf(file: File): Long = when {
        Files.isSymbolicLink(file.toPath()) -> 0
        file.isDirectory -> file.listFiles().orEmpty().sumOf(::sizeOf)
        else -> file.length()
    }

    private fun exportable(file: File): Boolean {
        val name = file.name
        if (Files.isSymbolicLink(file.toPath())) return false
        if (name in LAUNCHER_FILES || name in HIDDEN || name == DefaultModpackImporter.BACKUP_DIR || name == DefaultModpackImporter.STAGE_DIR || name == DefaultModpackImporter.UPDATE_MARKER || name == UpdateJournal.DIR) return false
        if ((name == InstanceIcon.FILE_NAME || name.startsWith(DefaultModpackImporter.ICON_FILE + ".")) && file.isFile) return false
        return true
    }

    private fun iconFile(instance: Instance): File? {
        val key = instance.icon.takeIf { InstanceIcon.isFile(it) } ?: return null
        val savedId = InstanceIcon.savedId(key)
        if (savedId != null) {
            File(File(paths.root, InstanceIcon.LIBRARY_DIR), "$savedId.png").takeIf { it.isFile }?.let { return it }
        }
        return File(paths.gameDir(instance.id), InstanceIcon.FILE_NAME).takeIf { it.isFile }
    }

    private fun isPackFile(path: String, folders: Set<String>?): Boolean {
        val bare = path.removeSuffix(DISABLED)
        if (folders != null && path.substringBefore('/') !in folders) return false
        return bare.endsWith(".jar") || bare.endsWith(".zip") || bare.endsWith(".litemod")
    }

    private fun mrpackHost(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.host in MRPACK_HOSTS
    }

    private fun ZipOutputStream.text(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray())
        closeEntry()
    }

    private fun ZipOutputStream.file(name: String, file: File) {
        putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    private fun hex(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun mdEscape(s: String) = s.replace(Regex("""([\\`*_{}\[\]<>()#+\-.!|])"""), """\\$1""")

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        private val PrettyJson = Json { prettyPrint = true }
        const val MRPACK_INDEX = "modrinth.index.json"
        private const val DISABLED = ".disabled"
        private const val ICON_KEY = "icon"
        private val MRPACK_FOLDERS = setOf("mods", "coremods", "resourcepacks", "texturepacks", "shaderpacks")
        /** Download hosts Modrinth accepts in a published .mrpack. */
        private val MRPACK_HOSTS = setOf("cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "gitlab.com")
        /** The launcher's own files in the instance folder. */
        val LAUNCHER_FILES = setOf(ModInfoStore.FILE_NAME, ManagedPacks.FILE_NAME, LaunchProfile.FILE_NAME, LaunchProfileStore.BASE_FILE_NAME, InstanceRepositoryImpl.META_FILE)
        /** Prism hides these from its export dialog. */
        private val HIDDEN = setOf("logs", "crash-reports", ".cache", ".fabric", ".quilt", ".DS_Store", "Thumbs.db", "thumbs.db")
    }
}
