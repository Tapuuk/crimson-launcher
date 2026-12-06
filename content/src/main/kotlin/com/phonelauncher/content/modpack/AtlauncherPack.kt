package com.phonelauncher.content.modpack

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.core.model.Loader
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** One version of an ATLauncher pack: its Configs.json, which lists every file and the loader. */
@Serializable
internal data class AtlConfigs(
    val version: String? = null,
    val minecraft: String,
    val loader: AtlLoader? = null,
    val mods: List<AtlMod> = emptyList(),
    val configs: AtlConfigsZip? = null,
    val noConfigs: Boolean = false,
)

@Serializable
internal data class AtlLoader(val type: String, val choose: Boolean = false, val metadata: JsonObject = JsonObject(emptyMap()))

@Serializable
internal data class AtlConfigsZip(val filesize: Long? = null, val sha1: String? = null)

@Serializable
internal data class AtlMod(
    val name: String,
    val version: String? = null,
    val url: String = "",
    val file: String,
    val download: String = "server",
    val md5: String? = null,
    val filesize: Long? = null,
    val type: String,
    val client: Boolean = true,
    val optional: Boolean = false,
    val selected: Boolean = false,
    val extractTo: String? = null,
    val extractFolder: String? = null,
    val description: String? = null,
    val website: String? = null,
) {
    /** What the launcher downloads by itself; a `browser` download is a web page the user has to click through. */
    fun downloadUrl(): String? = when (download) {
        "server" -> AtlauncherFormat.CDN + url.trimStart('/')
        "direct" -> url
        else -> null
    }

    /** The web page or off-site file link a `browser` or `direct` file is fetched from in a browser. */
    fun pageUrl(): String? = url.takeIf { download == "browser" || download == "direct" }

    /** Files the pack ships for the server only, and optional files the pack leaves off, aren't installed on their own. */
    val forClient: Boolean get() = client
    val installedByDefault: Boolean get() = !optional || selected
}

/** The pack file the launcher puts together for an ATLauncher pack version: the header below plus `overrides/`. */
@Serializable
internal data class AtlPackFile(
    val name: String,
    val safeName: String,
    val version: String,
    val iconUrl: String? = null,
    val configs: AtlConfigs,
)

internal object AtlauncherFormat {
    const val PACK_JSON = "atlauncher.json"
    const val OVERRIDES = "overrides/"
    const val CDN = "https://download.nodecdn.net/containers/atl/"

    fun configsUrl(safeName: String, version: String) = "${CDN}packs/${SafePaths.id(safeName, "pack name")}/versions/${SafePaths.id(version, "pack version")}/Configs.json"
    fun configsZipUrl(safeName: String, version: String) = configsUrl(safeName, version).removeSuffix(".json") + ".zip"
    fun iconUrl(safeName: String) = "https://cdn.atlcdn.net/images/packs/${safeName.lowercase()}.png"

    /** Old packs name no loader and ship Forge as a `forge` file instead; its file name carries the Maven version. */
    private val FORGE_FILE = Regex("""^(?:forge-(.+)-universal|minecraftforge-universal-(.+))$""")

    fun loaderOf(c: AtlConfigs): Pair<Loader, String?> {
        val l = c.loader
        if (l != null) {
            if (l.choose) throw BadModpackException("This modpack asks you to pick its loader version, which the launcher can't do yet.", "ATLauncher loader choose=true")
            fun meta(key: String) = (l.metadata[key] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
            val found = when (l.type.lowercase()) {
                "forge" -> Loader.FORGE to meta("version")
                "neoforge" -> Loader.NEOFORGE to meta("version")
                "fabric" -> Loader.FABRIC to meta("loader")
                "quilt" -> Loader.QUILT to meta("loader")
                else -> throw BadModpackException("This modpack uses a mod loader the launcher doesn't support.", "ATLauncher loader ${l.type}")
            }
            val version = found.second
                ?: throw BadModpackException("This modpack doesn't say which mod loader version it needs.", "No ${l.type} version in Configs.json")
            return found.first to SafePaths.id(version, "loader version")
        }
        val forge = c.mods.firstOrNull { it.type.equals("forge", ignoreCase = true) } ?: return Loader.VANILLA to null
        val match = FORGE_FILE.matchEntire(forge.file.removeSuffix(".jar"))
        val maven = match?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        if (maven == null || !maven.startsWith("${c.minecraft}-")) {
            throw BadModpackException("This modpack doesn't say which Forge version it needs.", "Unreadable Forge file ${forge.file}")
        }
        return Loader.FORGE to SafePaths.id(maven.removePrefix("${c.minecraft}-"), "loader version")
    }

    /** Where a file of this type goes in the game folder; null for the types the pack file handles itself. */
    fun folderOf(mod: AtlMod, minecraft: String): String? = when (mod.type.lowercase()) {
        "mods" -> "mods/"
        "dependency" -> "mods/$minecraft/"
        "resourcepack" -> "resourcepacks/"
        "texturepack" -> "texturepacks/"
        "shaderpack" -> "shaderpacks/"
        "coremods" -> "coremods/"
        "ic2lib" -> "mods/ic2/"
        "denlib" -> "mods/denlib/"
        "flan" -> "Flan/"
        "plugins" -> "plugins/"
        "forge", "extract" -> null
        "jar", "decomp" -> throw BadModpackException(
            "This modpack changes the game's own files, which the launcher can't do.",
            "ATLauncher file type ${mod.type} for ${mod.file}",
        )
        else -> throw BadModpackException("This modpack has a kind of file the launcher can't install.", "ATLauncher file type ${mod.type}")
    }

    /** Zips the pack puts unpacked into the game folder; the launcher unpacks them into the pack file's overrides. */
    fun extracts(c: AtlConfigs): List<AtlMod> =
        c.mods.filter { it.type.equals("extract", ignoreCase = true) && it.forClient && it.installedByDefault }

    /** The folder inside the game folder an extract zip goes to, and the folder inside the zip it takes. */
    fun extractTarget(mod: AtlMod): Pair<String, String> {
        val into = when (mod.extractTo?.lowercase()) {
            null, "root" -> ""
            "mods" -> "mods/"
            "coremods" -> "coremods/"
            else -> throw BadModpackException("This modpack has a kind of file the launcher can't install.", "ATLauncher extractTo ${mod.extractTo}")
        }
        val from = mod.extractFolder.orEmpty().replace("%s%", "/").trim('/').let { if (it.isEmpty()) "" else "$it/" }
        return into to from
    }

    /**
     * Writes the pack file: [header], then [configsZip]'s files, then each extract zip's. A path already written wins,
     * as ATLauncher unpacks the configs last over everything else.
     */
    fun write(target: File, header: ByteArray, configsZip: File?, extracts: List<Pair<File, AtlMod>>, limits: PackLimits = PackLimits()) {
        try {
            writeUnchecked(target, header, configsZip, extracts, CopyBudget(limits))
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    private fun writeUnchecked(target: File, header: ByteArray, configsZip: File?, extracts: List<Pair<File, AtlMod>>, budget: CopyBudget) {
        val written = HashSet<String>()
        ZipOutputStream(target.outputStream().buffered()).use { out ->
            out.putNextEntry(ZipEntry(PACK_JSON))
            out.write(header)
            out.closeEntry()
            fun copy(zip: File, from: String, into: String) = ZipFile(zip).use { z ->
                for (e in z.entries()) {
                    val name = e.name.replace('\\', '/')
                    if (e.isDirectory || name.endsWith('/') || !name.startsWith(from)) continue
                    val rest = name.removePrefix(from)
                    if (rest.isEmpty() || TechnicFormat.isZipJunk(rest)) continue
                    val path = OVERRIDES + SafePaths.relative(into + rest, "ATLauncher pack file path")
                    if (!written.add(path)) continue
                    out.putNextEntry(ZipEntry(path))
                    z.getInputStream(e).use { budget.copy(it, out, path) }
                    out.closeEntry()
                }
            }
            configsZip?.let { copy(it, "", "") }
            for ((zip, mod) in extracts) {
                val (into, from) = extractTarget(mod)
                copy(zip, from, into)
            }
        }
    }
}
