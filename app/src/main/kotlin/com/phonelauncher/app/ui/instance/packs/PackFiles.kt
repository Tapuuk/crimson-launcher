package com.phonelauncher.app.ui.instance.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** One pack in a pack folder; [fileName] never carries the `.disabled` suffix. */
data class Pack(
    val fileName: String,
    val enabled: Boolean,
    val description: String?,
    val icon: ByteArray?,
    val sizeBytes: Long,
    val formats: PackFormats? = null,
    val modifiedEpochMs: Long? = null,
) {
    val name: String get() = fileName.removeSuffix(".zip")

    override fun equals(other: Any?) = other is Pack && other.fileName == fileName && other.enabled == enabled &&
        other.description == description && other.sizeBytes == sizeBytes && other.icon.contentEquals(icon) &&
        other.formats == formats && other.modifiedEpochMs == modifiedEpochMs

    override fun hashCode() = fileName.hashCode()
}

/** Reads and changes a resource, shader or data pack folder. Packs are `.zip` files or folders. */
object PackFiles {
    const val DISABLED = ".disabled"
    private const val MAX_ICON_BYTES = 512 * 1024
    private const val MAX_MCMETA_BYTES = 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** A name present both on and off is listed once, as the turned-on pack the game loads. */
    fun list(dir: File, icons: Boolean = true): List<Pack> = dir.listFiles().orEmpty()
        .filter { isPack(it) }
        .sortedBy { it.name.endsWith(DISABLED) }
        .distinctBy { it.name.removeSuffix(DISABLED) }
        .map { read(it, icons) }
        .sortedBy { it.fileName.lowercase() }

    fun isPack(f: File): Boolean {
        val name = f.name.removeSuffix(DISABLED)
        if (name.startsWith(".")) return false
        return if (f.isDirectory) true else f.isFile && name.endsWith(".zip", ignoreCase = true)
    }

    /** Without [icon], [Pack.icon] stays null and `pack.png` is never read. */
    fun read(f: File, icon: Boolean = true): Pack {
        val (mcmeta, png) = try {
            if (f.isDirectory) {
                File(f, "pack.mcmeta").takeIf { it.isFile }?.inputStream()?.use { it.readAtMost(MAX_MCMETA_BYTES) }?.let(::String) to
                    (if (icon) iconBytes(f) else null)
            } else {
                ZipFile(f).use { zip ->
                    val meta = zip.getEntry("pack.mcmeta")?.let { e -> zip.getInputStream(e).use { it.readAtMost(MAX_MCMETA_BYTES) } }?.let(::String)
                    meta to (if (icon) iconOf(zip) else null)
                }
            }
        } catch (_: IOException) {
            null to null
        } catch (_: TooLarge) {
            null to null
        }
        return Pack(
            fileName = f.name.removeSuffix(DISABLED),
            enabled = !f.name.endsWith(DISABLED),
            description = mcmeta?.let(::description),
            icon = png,
            sizeBytes = if (f.isFile) f.length() else 0,
            formats = mcmeta?.let(PackFormat::parse),
            modifiedEpochMs = f.lastModified().takeIf { it > 0 },
        )
    }

    /** The pack's `pack.png`, or null when it has none or it is too big to be an icon. */
    fun iconBytes(f: File): ByteArray? = try {
        if (f.isDirectory) File(f, "pack.png").takeIf { it.isFile }?.inputStream()?.use { it.readAtMost(MAX_ICON_BYTES) }
        else ZipFile(f).use(::iconOf)
    } catch (_: IOException) {
        null
    } catch (_: TooLarge) {
        null
    }

    private fun iconOf(zip: ZipFile): ByteArray? =
        zip.getEntry("pack.png")?.takeIf { it.size in 1..MAX_ICON_BYTES.toLong() }?.let { e -> zip.getInputStream(e).use { it.readAtMost(MAX_ICON_BYTES) } }

    /** The plain text of `pack.description`, a string or a chat component; null when there is none. */
    fun description(mcmeta: String): String? {
        val pack = try {
            (json.parseToJsonElement(mcmeta.removePrefix("\uFEFF")) as? JsonObject)?.get("pack") as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return pack["description"]?.let(::plainText)?.replace(FORMATTING, "")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private val FORMATTING = Regex("§.")

    private fun plainText(e: JsonElement): String = when (e) {
        is JsonNull -> ""
        is JsonPrimitive -> e.contentOrNull.orEmpty()
        is JsonArray -> e.joinToString("") { plainText(it) }
        is JsonObject -> (e["text"]?.let(::plainText) ?: e["translate"]?.let(::plainText).orEmpty()) +
            (e["extra"] as? JsonArray)?.joinToString("") { plainText(it) }.orEmpty()
    }

    internal class TooLarge : Exception()

    /** Reads up to [max] bytes, and throws [TooLarge] when there are more, whatever size the zip claims. */
    internal fun InputStream.readAtMost(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf, 0, minOf(buf.size, max + 1 - out.size()))
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > max) throw TooLarge()
        }
    }

    fun fileOf(dir: File, fileName: String): File? =
        listOf(File(dir, fileName), File(dir, fileName + DISABLED)).firstOrNull { it.exists() }

    /** Renames to or from `<name>.disabled`; nothing to do when it already is in that state. */
    fun setEnabled(dir: File, fileName: String, enabled: Boolean) {
        val on = File(dir, fileName)
        val off = File(dir, fileName + DISABLED)
        val (from, to) = if (enabled) off to on else on to off
        if (to.exists() && !from.exists()) return
        if (!from.exists()) throw IOException("No pack $fileName")
        if (!from.renameTo(to)) throw IOException("Could not rename ${from.name}")
    }
}
