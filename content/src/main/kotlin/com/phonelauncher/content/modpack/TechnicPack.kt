package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.Loader
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.phonelauncher.content.files.SafePaths
import java.io.File
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What a Technic modpack zip says about itself; its game files sit at the zip root next to `bin/`. */
internal data class TechnicInstance(
    val name: String,
    val minecraftVersion: String,
    val loader: Loader,
    val loaderVersion: String?,
)

/** Reads Technic's version files the way Prism's TechnicPackProcessor does. */
internal object TechnicFormat {
    const val BIN = "bin/"
    const val MODPACK_JAR = "bin/modpack.jar"
    const val VERSION_JSON = "bin/version.json"
    const val JAR_VERSION_JSON = "version.json"
    const val JAR_FML_PROPERTIES = "fmlversion.properties"
    const val JAR_FORGE_PROPERTIES = "forgeversion.properties"

    private const val VANILLA_MAIN = "net.minecraft.client.main.Main"
    private val PLAIN_GAME_VERSION = Regex("""\d+\.\d+(\.\d+)?""")

    /** A loader library and its version; [mcPrefixed] versions read `<minecraft>-<loader>`. */
    private data class Found(val loader: Loader, val version: String?, val mcPrefixed: Boolean)

    fun fromVersionJson(name: String, json: JsonObject): TechnicInstance = try {
        read(name, json)
    } catch (e: IllegalArgumentException) {
        throw BadModpackException("This modpack file is damaged.", "Bad Technic version.json: ${e.message}", e)
    }

    private fun read(name: String, json: JsonObject): TechnicInstance {
        val libraries = json["libraries"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
        val args = json["arguments"]?.jsonObject?.get("game")?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        fun after(flag: String) = args.indexOf(flag).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }?.ifBlank { null }

        val found = libraries.firstNotNullOfOrNull { lib ->
            val parts = lib.split(':')
            val group = parts.getOrNull(0)
            val artifact = parts.getOrNull(1)
            val version = parts.getOrNull(2)?.ifBlank { null }
            when {
                group == "net.minecraftforge" && artifact == "forge" -> Found(Loader.FORGE, version, mcPrefixed = true)
                group == "net.minecraftforge" && artifact == "minecraftforge" -> Found(Loader.FORGE, version, mcPrefixed = false)
                group == "net.neoforged" && artifact == "forge" -> Found(Loader.NEOFORGE, version, mcPrefixed = true)
                group == "net.neoforged" && artifact == "neoforge" -> Found(Loader.NEOFORGE, version, mcPrefixed = false)
                group == "net.neoforged.fancymodloader" ->
                    Found(Loader.NEOFORGE, after("--fml.neoForgeVersion") ?: after("--fml.forgeVersion"), mcPrefixed = false)
                group == "net.fabricmc" && artifact == "fabric-loader" -> Found(Loader.FABRIC, version, mcPrefixed = false)
                group == "org.quiltmc" && artifact == "quilt-loader" -> Found(Loader.QUILT, version, mcPrefixed = false)
                else -> null
            }
        }
        if (found == null && json["mainClass"]?.jsonPrimitive?.contentOrNull != VANILLA_MAIN) {
            throw BadModpackException(
                "This modpack uses a mod loader the launcher doesn't support.",
                "No known loader library and mainClass ${json["mainClass"]} in the Technic version.json",
            )
        }
        val prefixed = found?.version?.takeIf { found.mcPrefixed && '-' in it }
        val mc = json["inheritsFrom"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
            ?: prefixed?.substringBefore('-')
            ?: json["id"]?.jsonPrimitive?.contentOrNull?.takeIf { PLAIN_GAME_VERSION.matches(it) }
            ?: throw BadModpackException("This modpack doesn't say which Minecraft version it needs.", "No game version in the Technic version.json")
        val version = found?.version?.let { if (found.mcPrefixed) it.removePrefix("$mc-") else it }
        return TechnicInstance(name, mc, found?.loader ?: Loader.VANILLA, version)
    }

    /** A 1.6-era Forge jar has no version.json, only FML's and Forge's build properties. */
    fun fromForgeProperties(name: String, fml: Properties, forge: Properties?): TechnicInstance {
        val mc = fml.getProperty("fmlbuild.mcversion")?.trim()?.takeIf { PLAIN_GAME_VERSION.matches(it) }
            ?: throw BadModpackException("This modpack doesn't say which Minecraft version it needs.", "No fmlbuild.mcversion in $JAR_FML_PROPERTIES")
        val numbers = listOf("major", "minor", "revision", "build").map { forge?.getProperty("forge.$it.number")?.trim() }
        if (numbers.any { it.isNullOrEmpty() || it.any { c -> !c.isDigit() } }) {
            throw BadModpackException("This modpack doesn't say which Forge version it needs.", "No full Forge version in $JAR_FORGE_PROPERTIES")
        }
        return TechnicInstance(name, mc, Loader.FORGE, numbers.joinToString("."))
    }

    /**
     * Puts a Solder build's mod zips together into one Technic zip. The Technic launcher unpacks them in order over each
     * other, so for a path in several zips the last one wins. Windows `\` separators are written as `/`.
     */
    fun merge(target: File, zips: List<File>, limits: PackLimits = PackLimits()) {
        val owner = HashMap<String, Int>()
        zips.forEachIndexed { i, zip ->
            ZipFile(zip).use { z ->
                for (e in z.entries()) {
                    val name = e.name.replace('\\', '/')
                    if (!e.isDirectory && !name.endsWith('/') && !isZipJunk(name)) owner[SafePaths.relative(name, "Technic file path")] = i
                }
            }
        }
        val budget = CopyBudget(limits)
        try {
            ZipOutputStream(target.outputStream().buffered()).use { out ->
                zips.forEachIndexed { i, zip ->
                    ZipFile(zip).use { z ->
                        for (e in z.entries()) {
                            val name = e.name.replace('\\', '/')
                            if (e.isDirectory || name.endsWith('/') || owner[name] != i) continue
                            out.putNextEntry(ZipEntry(name))
                            z.getInputStream(e).use { budget.copy(it, out, name) }
                            out.closeEntry()
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /** Files a zip tool adds that are never game files. A path with `..` is still refused, never skipped. */
    fun isZipJunk(path: String): Boolean {
        val segments = path.split('/')
        if (".." in segments) return false
        return segments.first() == "__MACOSX" || segments.last() == ".DS_Store" || segments.last() == "Thumbs.db"
    }
}
