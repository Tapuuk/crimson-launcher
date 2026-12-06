package com.phonelauncher.content.worlds

import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import kotlin.io.path.name

/**
 * A data pack of one world. [name] is its file or folder name without `.disabled`; the game knows an enabled pack
 * as `file/<name>`. [enabled] says whether the pack is in `datapacks/`, which is all the switch changes;
 * [disabledInGame] says the world's level.dat lists it as disabled (`/datapack disable`), so the game skips it
 * even though it is there.
 */
data class DataPack(
    val name: String,
    val folder: Boolean,
    val enabled: Boolean,
    val disabledInGame: Boolean,
    val sizeBytes: Long,
    val description: String?,
)

/** The picked file is no data pack. [nestedIn] names the one top folder that holds `pack.mcmeta`, if that is why. */
class NotADataPackException(val nestedIn: String?) : IOException(
    if (nestedIn != null) "The data pack is one folder too deep, inside $nestedIn/" else "No pack.mcmeta at the top of the zip",
)

/**
 * The data packs of one world. A zip is disabled by adding `.disabled` to its name, which the game skips. A folder
 * is moved to the launcher's `datapacks.disabled/` beside `datapacks/`, since the game loads any folder in
 * `datapacks/` that has pack.mcmeta, whatever it is called. The world must be a folder right inside `saves/`, and no
 * link is followed anywhere on the way, so nothing outside the instance is read, moved or deleted. Disk work; run
 * it off the main thread.
 */
class WorldDataPacks(gameDir: File, worldFolder: String) {
    private val game: Path = gameDir.toPath().toAbsolutePath().normalize()
    private val world: Path = WorldStore(gameDir).dir(worldFolder).toPath().toAbsolutePath().normalize()

    fun list(): List<DataPack> {
        val offInGame = disabledInLevelDat()
        val on = dir(DATAPACKS, create = false)?.let { entries(it) }.orEmpty().mapNotNull { p ->
            when {
                Files.isDirectory(p, NOFOLLOW) -> pack(p, p.name.removeSuffix(DISABLED), true, "file/${p.name}" in offInGame)
                !Files.isRegularFile(p, NOFOLLOW) -> null
                p.name.endsWith(".zip") -> pack(p, p.name, true, "file/${p.name}" in offInGame)
                p.name.endsWith(".zip$DISABLED") -> pack(p, p.name.removeSuffix(DISABLED), false, false)
                else -> null
            }
        }
        val off = dir(DISABLED_FOLDERS, create = false)?.let { entries(it) }.orEmpty()
            .filter { Files.isDirectory(it, NOFOLLOW) }
            .map { pack(it, it.name, false, false) }
        return (on + off).sortedWith(compareBy<DataPack> { it.name.lowercase() }.thenByDescending { it.enabled }).distinctBy { it.name }
    }

    /** Copies a data pack zip in, under a name no other pack of this world has. */
    fun add(input: InputStream, fileName: String): DataPack {
        val dir = dir(DATAPACKS, create = true)!!
        val tmp = Files.createTempFile(dir, ".add-", ".tmp")
        try {
            Files.newOutputStream(tmp).use { input.copyTo(it) }
            checkPack(tmp)
            val base = WorldStore.safeFolderName(fileName.removeSuffix(DISABLED).removeSuffix(".zip"))
            var name = "$base.zip"
            var n = 2
            while (taken(name)) name = "$base (${n++}).zip"
            Files.move(tmp, dir.resolve(name), StandardCopyOption.ATOMIC_MOVE)
            return list().first { it.name == name }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    fun setEnabled(name: String, enabled: Boolean) {
        val from = locate(name)
        val isFolder = Files.isDirectory(from, NOFOLLOW)
        val to = when {
            enabled && isFolder -> dir(DATAPACKS, create = true)!!.resolve(name)
            enabled -> from.resolveSibling(name)
            isFolder -> dir(DISABLED_FOLDERS, create = true)!!.resolve(name)
            else -> from.resolveSibling(name + DISABLED)
        }
        if (to == from) return
        if (Files.exists(to, NOFOLLOW)) throw IOException("$name is there twice")
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
    }

    /** The world's `datapacks/`, made if missing, reached without following a link. */
    fun folder(): File = dir(DATAPACKS, create = true)!!.toFile()

    /** Where the pack is on disk now, for moving it to the trash; never a link. */
    fun fileOf(name: String): File = locate(name).toFile()

    private fun locate(name: String): Path {
        require(name.isNotEmpty() && '/' !in name && '\\' !in name && '\u0000' !in name && name != "." && name != "..") { "Bad data pack name" }
        val packs = dir(DATAPACKS, create = false)
        val candidates = listOfNotNull(
            packs?.resolve(name),
            packs?.resolve(name + DISABLED),
            dir(DISABLED_FOLDERS, create = false)?.resolve(name),
        )
        return candidates.firstOrNull { Files.exists(it, NOFOLLOW) && !Files.isSymbolicLink(it) } ?: throw IOException("No data pack $name")
    }

    private fun taken(name: String) = runCatching { locate(name) }.isSuccess

    /**
     * `saves/<world>/<name>` with every step checked: no step is a link, and the world exists. [name] is made when
     * [create], else null while it is missing.
     */
    private fun dir(name: String, create: Boolean): Path? {
        if (world.parent != game.resolve(SAVES)) throw IOException("No world ${world.name}")
        var dir = game
        for (part in listOf(SAVES, world.name, name)) {
            dir = dir.resolve(part)
            when {
                Files.isSymbolicLink(dir) -> throw IOException("$SAVES/${world.name}/$name goes through a link")
                Files.isDirectory(dir, NOFOLLOW) -> Unit
                Files.exists(dir, NOFOLLOW) -> throw IOException("$part is not a folder")
                part != name -> throw IOException("No world ${world.name}")
                create -> Files.createDirectory(dir)
                else -> return null
            }
        }
        return dir
    }

    private fun entries(dir: Path): List<Path> = Files.newDirectoryStream(dir).use { s ->
        s.filter { !it.name.startsWith(".") && !Files.isSymbolicLink(it) }
    }

    private fun pack(p: Path, name: String, enabled: Boolean, disabledInGame: Boolean) = DataPack(
        name = name,
        folder = Files.isDirectory(p, NOFOLLOW),
        enabled = enabled,
        disabledInGame = disabledInGame,
        sizeBytes = size(p),
        description = runCatching { description(p) }.getOrNull(),
    )

    private fun size(p: Path): Long {
        if (!Files.isDirectory(p, NOFOLLOW)) return Files.size(p)
        return Files.walk(p, MAX_DEPTH).use { s -> s.filter { Files.isRegularFile(it, NOFOLLOW) }.mapToLong { Files.size(it) }.sum() }
    }

    /** Ids the world's level.dat lists under `DataPacks.Disabled`, like `file/Trees.zip`. */
    private fun disabledInLevelDat(): Set<String> = runCatching {
        val level = world.resolve(WorldStore.LEVEL_DAT)
        if (!Files.isRegularFile(level, NOFOLLOW)) return emptySet()
        Nbt.readFile(level.toFile()).tag.compound("Data")?.compound("DataPacks")?.list("Disabled")?.items
            ?.mapNotNull { (it as? Tag.Str)?.value }?.toSet()
    }.getOrNull().orEmpty()

    private fun checkPack(zip: Path) {
        val names = runCatching { ZipFile(zip.toFile()).use { z -> z.entries().asSequence().map { it.name }.toList() } }
            .getOrElse { throw NotADataPackException(null) }
        if (PACK_MCMETA in names) return
        val tops = names.map { it.substringBefore('/') }.toSet()
        val top = tops.singleOrNull()
        throw NotADataPackException(top?.takeIf { "$it/$PACK_MCMETA" in names })
    }

    private fun description(p: Path): String? {
        val bytes = if (Files.isDirectory(p, NOFOLLOW)) {
            val mcmeta = p.resolve(PACK_MCMETA)
            if (!Files.isRegularFile(mcmeta, NOFOLLOW) || Files.size(mcmeta) > MAX_MCMETA) return null
            Files.readAllBytes(mcmeta)
        } else {
            ZipFile(p.toFile()).use { z ->
                val e = z.getEntry(PACK_MCMETA) ?: return null
                z.getInputStream(e).use { it.readAtMost(MAX_MCMETA + 1) }
            }
        }
        if (bytes.size > MAX_MCMETA) return null
        val description = Json.parseToJsonElement(bytes.decodeToString()).jsonObject["pack"]?.jsonObject?.get("description") ?: return null
        return plain(description, 0).trim().ifEmpty { null }
    }

    private fun InputStream.readAtMost(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** The text of a description, a plain string or a chat component (object or array of them). */
    private fun plain(e: JsonElement, depth: Int): String = when {
        depth > MAX_TEXT_DEPTH -> ""
        e is JsonPrimitive -> e.content
        e is JsonArray -> e.joinToString("") { plain(it, depth + 1) }
        e is JsonObject -> (e["text"]?.let { plain(it, depth + 1) } ?: "") + (e["extra"]?.let { plain(it, depth + 1) } ?: "")
        else -> ""
    }

    companion object {
        const val DATAPACKS = "datapacks"
        const val DISABLED_FOLDERS = "datapacks.disabled"
        const val DISABLED = ".disabled"
        private const val SAVES = "saves"
        private const val PACK_MCMETA = "pack.mcmeta"
        private const val MAX_MCMETA = 64 * 1024
        private const val MAX_DEPTH = 32
        private const val MAX_TEXT_DEPTH = 16
        private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS
    }
}
