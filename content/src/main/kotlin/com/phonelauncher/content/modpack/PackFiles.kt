package com.phonelauncher.content.modpack

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.install.InstallException
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.ByteArrayOutputStream
import java.io.Closeable
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.storage.InstanceRepositoryImpl
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.UpdateJournal
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.Properties
import java.nio.charset.Charset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class BadModpackException(fallbackText: String, message: String, cause: Throwable? = null) :
    InstallException("ERROR_BAD_MODPACK", fallbackText, message, cause)

class ModpackTooBigException(message: String) :
    InstallException("ERROR_MODPACK_TOO_BIG", "This modpack is too big to unpack.", message)

class ModpackStorageException(message: String, cause: Throwable? = null) :
    InstallException("ERROR_STORAGE", "Could not save the modpack's files. Check that the phone has free space.", message, cause)

class CurseForgeUnsupportedException :
    InstallException("ERROR_CURSEFORGE_UNSUPPORTED", CURSEFORGE_UNSUPPORTED_TEXT, "CurseForge modpack zip")

const val CURSEFORGE_UNSUPPORTED_TEXT = "CurseForge packs aren't supported. Look for the pack on Modrinth."

@Serializable
internal data class MrpackIndex(
    val formatVersion: Int,
    val game: String,
    val versionId: String? = null,
    val name: String,
    val summary: String? = null,
    val files: List<MrpackFile> = emptyList(),
    val dependencies: Map<String, String> = emptyMap(),
)

@Serializable
internal data class MrpackFile(
    val path: String,
    val hashes: Map<String, String> = emptyMap(),
    val env: MrpackEnv? = null,
    val downloads: List<String> = emptyList(),
    val fileSize: Long? = null,
)

@Serializable
internal data class MrpackEnv(val client: String? = null, val server: String? = null)

/** A mod jar shipped inside the pack's overrides; hashed while the pack is read. */
internal data class OverrideMod(val path: String, val sha1: String, val size: Long)

internal sealed interface PackContents {
    /** Target path in the game folder -> zip entry name, with client-overrides already winning. */
    val overrides: Map<String, String>
    val overrideMods: List<OverrideMod>

    data class Modrinth(
        val index: MrpackIndex,
        override val overrides: Map<String, String>,
        override val overrideMods: List<OverrideMod>,
    ) : PackContents

    data class Prism(
        val instance: PrismInstance,
        override val overrides: Map<String, String>,
        override val overrideMods: List<OverrideMod>,
        /** Mods the instance lists as CurseForge-only whose jar the zip doesn't hold, by name. */
        val notAvailable: List<String> = emptyList(),
    ) : PackContents

    data class Technic(
        val instance: TechnicInstance,
        override val overrides: Map<String, String>,
        override val overrideMods: List<OverrideMod>,
    ) : PackContents

    data class ATLauncher(
        val pack: AtlPackFile,
        override val overrides: Map<String, String>,
        override val overrideMods: List<OverrideMod>,
    ) : PackContents
}

internal data class PackLimits(
    val maxZipEntries: Int = 100_000,
    val maxIndexBytes: Long = 16L * 1024 * 1024,
    val maxIndexFiles: Int = 10_000,
    val maxOverrideFiles: Int = 50_000,
    val maxOverrideBytes: Long = 2L * 1024 * 1024 * 1024,
    val maxNestedJarBytes: Long = 128L * 1024 * 1024,
    val maxEntryBytes: Long = 1024L * 1024 * 1024,
)

/** Copies files into a pack being put together, and stops with [ModpackTooBigException] once one file or all of them are too big. */
internal class CopyBudget(private val limits: PackLimits) {
    private var total = 0L
    private val buf = ByteArray(64 * 1024)

    fun copy(input: InputStream, out: OutputStream, name: String) {
        var entry = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return
            entry += n
            total += n
            if (entry > limits.maxEntryBytes) throw ModpackTooBigException("$name is over ${limits.maxEntryBytes} bytes")
            if (total > limits.maxOverrideBytes) throw ModpackTooBigException("Pack files exceed ${limits.maxOverrideBytes} bytes")
            out.write(buf, 0, n)
        }
    }
}

/** Reads .mrpack, Prism/MultiMC instance and Technic zips without trusting any name or size inside them. */
internal class PackReader(private val limits: PackLimits = PackLimits()) {

    suspend fun read(pack: File): PackContents = open(pack) { zip ->
        if (zip.size() > limits.maxZipEntries) throw ModpackTooBigException("${zip.size()} zip entries")
        val mrpack = zip.base(MRPACK_INDEX)
        val manifest = zip.base(CF_MANIFEST)
        val technic = technicBase(zip)
        val atlauncher = zip.getEntry(AtlauncherFormat.PACK_JSON)
        when {
            atlauncher != null -> {
                val pack = decode(AtlPackFile.serializer(), readIndex(zip, atlauncher))
                if (pack.configs.mods.size > limits.maxIndexFiles) throw ModpackTooBigException("${pack.configs.mods.size} files in Configs.json")
                val overrides = overrides(zip, listOf(AtlauncherFormat.OVERRIDES.removeSuffix("/")))
                PackContents.ATLauncher(pack, overrides, hashMods(zip, overrides))
            }
            mrpack != null -> {
                val index = decode(MrpackIndex.serializer(), readIndex(zip, zip.getEntry(mrpack + MRPACK_INDEX)!!))
                if (index.files.size > limits.maxIndexFiles) throw ModpackTooBigException("${index.files.size} files in the index")
                val overrides = overrides(zip, listOf(mrpack + "overrides", mrpack + "client-overrides"))
                PackContents.Modrinth(index, overrides, hashMods(zip, overrides))
            }
            prismCfg(zip) != null -> {
                val instance = prismInstance(zip, prismCfg(zip)!!)
                val overrides = overrides(zip, listOf(instance.base + instance.gameFolder))
                PackContents.Prism(instance, overrides, hashMods(zip, overrides), curseForgeOnly(zip, instance, overrides))
            }
            technic != null -> {
                val instance = technicInstance(zip, pack, technic)
                val overrides = overrides(zip, listOf(technic.removeSuffix("/")), skip = { it.startsWith(technic + TechnicFormat.BIN) })
                PackContents.Technic(instance, overrides, hashMods(zip, overrides))
            }
            manifest != null -> {
                val probe = decode(JsonObject.serializer(), readIndex(zip, zip.getEntry(manifest + CF_MANIFEST)!!))
                if (probe["minecraft"] != null || probe["manifestType"]?.jsonPrimitive?.contentOrNull == "minecraftModpack") throw CurseForgeUnsupportedException()
                throw BadModpackException("This file is not a modpack.", "${pack.name} has a $CF_MANIFEST that is not a CurseForge manifest")
            }
            else -> throw BadModpackException(
                "This file is not a modpack.",
                "${pack.name} has no $MRPACK_INDEX, instance.cfg or ${TechnicFormat.MODPACK_JAR}",
            )
        }
    }

    private fun prismInstance(zip: PackZip, cfgName: String): PrismInstance {
        val base = cfgName.removeSuffix(PrismFormat.INSTANCE_CFG)
        val cfg = PrismFormat.parseCfg(readIndex(zip, zip.getEntry(cfgName)!!))
        val packEntry = zip.getEntry(base + PrismFormat.MMC_PACK)
            ?: throw BadModpackException("This instance was made by an older launcher this one can't read.", "No mmc-pack.json next to instance.cfg")
        val components = decode(MmcPack.serializer(), readIndex(zip, packEntry)).components
        val mc = components.firstOrNull { it.uid == PrismFormat.MINECRAFT_UID }?.anyVersion
            ?: throw BadModpackException("This modpack doesn't say which Minecraft version it needs.", "No net.minecraft component")
        val loaders = components.mapNotNull { c -> PrismFormat.loaderOf(c.uid)?.let { it to c.anyVersion } }
        if (loaders.size > 1) throw BadModpackException("This modpack asks for more than one mod loader.", "Loaders: ${loaders.map { it.first }}")
        val unknownLoader = components.firstOrNull { it.uid in UNSUPPORTED_UIDS }
        if (unknownLoader != null) throw BadModpackException("This modpack uses a mod loader the launcher doesn't support.", "Unsupported loader ${unknownLoader.uid}")
        val (loader, loaderVersion) = loaders.firstOrNull() ?: (Loader.VANILLA to null)
        val gameFolder = listOf("minecraft/", ".minecraft/").firstOrNull { folder ->
            zip.names.any { it.startsWith(base + folder) }
        } ?: ".minecraft/"
        val iconKey = cfg[PrismFormat.ICON_KEY]?.takeIf { it.isNotBlank() && '/' !in it && '\\' !in it }
        val icon = (iconKey?.let { key -> ICON_EXTENSIONS.map { base + key + it } }.orEmpty() + (base + "icon.png"))
            .firstOrNull { zip.getEntry(it) != null }
        val managed = cfg["ManagedPack"]?.toBooleanStrictOrNull()?.takeIf { it }?.let {
            PrismManagedPack(
                type = cfg["ManagedPackType"].orEmpty(),
                id = cfg["ManagedPackID"]?.ifBlank { null },
                versionId = cfg["ManagedPackVersionID"]?.ifBlank { null },
                name = cfg["ManagedPackName"]?.ifBlank { null },
                versionName = cfg["ManagedPackVersionName"]?.ifBlank { null },
            )
        }
        val settings = PrismFormat.settingsOf(cfg)
        val (jvmArgs, droppedJvmArgs) = PrismFormat.phoneJvmArgs(settings.extraJvmArgs)
        return PrismInstance(
            base, gameFolder.removeSuffix("/"), cfg["name"]?.ifBlank { null }, mc, loader, loaderVersion, icon, managed,
            builtInIcon = iconKey?.takeIf { icon == null && PrismFormat.isBuiltInIcon(it) },
            // With nothing left, the instance uses the phone's own Java arguments instead of none.
            settings = settings.copy(extraJvmArgs = jvmArgs, jvmArgsOverride = settings.jvmArgsOverride?.takeIf { jvmArgs.isNotEmpty() }),
            droppedJvmArgs = droppedJvmArgs,
            playTimeMs = cfg[PrismFormat.TOTAL_TIME_PLAYED]?.trim()?.toLongOrNull()?.takeIf { it in 1..MAX_PLAY_SECONDS }?.times(1000) ?: 0,
            lastPlayedEpochMs = cfg[PrismFormat.LAST_LAUNCH_TIME]?.trim()?.toLongOrNull()?.takeIf { it > 0 },
            packList = managed?.let { prismPackList(zip, base) },
        )
    }

    /** Prism keeps a packwiz-style file per mod in mods/.index; one that points at CurseForge alone, with no jar in the zip, can't be installed. */
    private fun curseForgeOnly(zip: PackZip, instance: PrismInstance, overrides: Map<String, String>): List<String> {
        val dir = instance.base + instance.gameFolder + "/mods/.index/"
        val present = overrides.keys.map { it.removeSuffix(".disabled") }.toSet()
        return zip.names.filter { it.startsWith(dir) && it.endsWith(".pw.toml") }.take(limits.maxIndexFiles).mapNotNull { name ->
            val text = try {
                readIndex(zip, zip.getEntry(name)!!)
            } catch (e: InstallException) {
                return@mapNotNull null
            }
            PrismFormat.curseForgeOnlyName(text, present)
        }.sorted()
    }

    /** A damaged or oversized list counts as none: then nothing in the zip is taken for the pack's. */
    private fun prismPackList(zip: PackZip, base: String): PrismPackList? = try {
        val index = zip.getEntry(base + PRISM_MRPACK_INDEX)?.let { decode(MrpackIndex.serializer(), readIndex(zip, it)) }
        when {
            index != null -> PrismPackList(
                paths = index.files.map { it.path }.toSet(),
                sha1s = index.files.mapNotNull { it.hashes["sha1"]?.lowercase() }.toSet(),
            )
            else -> null
        }
    } catch (e: InstallException) {
        null
    }

    /** Like Prism, the version files inside bin/modpack.jar win over bin/version.json. */
    private suspend fun technicInstance(zip: PackZip, pack: File, base: String): TechnicInstance {
        val name = pack.nameWithoutExtension
        zip.getEntry(base + TechnicFormat.MODPACK_JAR)?.let { jar -> fromModpackJar(zip, jar, pack, name)?.let { return it } }
        val entry = zip.getEntry(base + TechnicFormat.VERSION_JSON)
            ?: throw BadModpackException(
                "This Technic modpack is too old for the launcher to read.",
                "${TechnicFormat.MODPACK_JAR} has no ${TechnicFormat.JAR_VERSION_JSON} or ${TechnicFormat.JAR_FML_PROPERTIES}, and there is no ${TechnicFormat.VERSION_JSON}",
            )
        return TechnicFormat.fromVersionJson(name, technicJson(readIndex(zip, entry)))
    }

    private suspend fun fromModpackJar(zip: PackZip, jar: ZipEntry, pack: File, name: String): TechnicInstance? = nestedJar(zip, jar, pack) { inner ->
        val json = inner.getEntry(TechnicFormat.JAR_VERSION_JSON)
        val fml = inner.getEntry(TechnicFormat.JAR_FML_PROPERTIES)
        when {
            json != null -> TechnicFormat.fromVersionJson(name, technicJson(readIndex(inner, json)))
            fml != null -> TechnicFormat.fromForgeProperties(
                name,
                properties(inner, fml),
                inner.getEntry(TechnicFormat.JAR_FORGE_PROPERTIES)?.let { properties(inner, it) },
            )
            else -> null
        }
    }

    /** Copies a jar out of the pack, capped and cancellable, so its entries are read without inflating the rest of it. */
    private suspend fun <T> nestedJar(zip: PackZip, jar: ZipEntry, pack: File, block: (PackZip) -> T): T {
        val cap = limits.maxNestedJarBytes
        if (jar.size > cap) throw ModpackTooBigException("${jar.name} is ${jar.size} bytes")
        val context = currentCoroutineContext()
        val temp = File.createTempFile("technic-", ".jar", pack.absoluteFile.parentFile)
        try {
            try {
                zip.getInputStream(jar).use { input ->
                    temp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            context.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > cap) throw ModpackTooBigException("${jar.name} is over $cap bytes")
                            output.write(buf, 0, n)
                        }
                    }
                }
                return PackZip.of(ZipFile(temp)).use(block)
            } catch (e: ZipException) {
                throw BadModpackException("This modpack file is damaged.", "Can't read ${jar.name}: ${e.message}", e)
            } catch (e: IOException) {
                throw BadModpackException("This modpack file is damaged.", "Can't read ${jar.name}: ${e.message}", e)
            }
        } finally {
            temp.delete()
        }
    }

    private fun technicJson(text: String) = try {
        ContentJson.parseToJsonElement(text).jsonObject
    } catch (e: IllegalArgumentException) {
        throw BadModpackException("This modpack file is damaged.", "Bad Technic version.json: ${e.message}", e)
    }

    private fun properties(zip: PackZip, entry: ZipEntry) = Properties().apply { load(readIndex(zip, entry).reader()) }

    /** The name of instance.cfg at the root, or inside one top folder as MultiMC exports it. */
    private fun prismCfg(zip: PackZip): String? =
        PrismFormat.INSTANCE_CFG.takeIf { zip.getEntry(it) != null } ?: zip.names.firstOrNull { name ->
            name.endsWith("/" + PrismFormat.INSTANCE_CFG) && name.count { it == '/' } == 1
        }

    /** Reads one small file out of the pack, such as an icon; null when it is missing or too big. */
    fun readSmall(pack: File, entryName: String, max: Long = MAX_ICON_BYTES): ByteArray? = open(pack) { zip ->
        val entry = zip.getEntry(entryName) ?: return@open null
        val bytes = zip.getInputStream(entry).use { it.readAtMost(max + 1) }
        bytes.takeIf { it.size <= max }
    }

    /** Copies the overrides into [gameDir]; [onFile] gets the count copied so far. */
    suspend fun extract(pack: File, overrides: Map<String, String>, gameDir: File, onFile: suspend (Int) -> Unit) {
        val budget = Budget(limits.maxOverrideBytes)
        open(pack) { zip ->
            overrides.entries.forEachIndexed { i, (target, entryName) ->
                currentCoroutineContext().ensureActive()
                val entry = zip.getEntry(entryName) ?: throw BadModpackException("This modpack file is damaged.", "Missing $entryName")
                val out = SafePaths.resolve(gameDir, target, "modpack override path")
                val output = try {
                    out.parentFile?.mkdirs()
                    out.outputStream()
                } catch (e: IOException) {
                    throw ModpackStorageException("Can't write $target: ${e.message}", e)
                }
                output.use { stream(zip, entry, budget, it) }
                onFile(i + 1)
            }
        }
    }

    private class Budget(val max: Long) {
        var used = 0L
    }

    /**
     * Reading failures mean a damaged pack, writing failures mean the phone's storage. ZipFile checks no CRC, so a
     * stored entry with flipped bytes would otherwise copy without a word.
     */
    private suspend fun stream(zip: PackZip, entry: ZipEntry, budget: Budget, output: OutputStream?, digest: MessageDigest? = null) {
        val context = currentCoroutineContext()
        val buf = ByteArray(64 * 1024)
        val crc = CRC32()
        val input = try {
            zip.getInputStream(entry)
        } catch (e: IOException) {
            throw BadModpackException("This modpack file is damaged.", "Can't read ${entry.name}: ${e.message}", e)
        }
        input.use {
            while (true) {
                val n = try {
                    input.read(buf)
                } catch (e: IOException) {
                    throw BadModpackException("This modpack file is damaged.", "Can't read ${entry.name}: ${e.message}", e)
                }
                if (n < 0) break
                crc.update(buf, 0, n)
                budget.used += n
                if (budget.used > budget.max) throw ModpackTooBigException("Overrides exceed ${budget.max} bytes")
                digest?.update(buf, 0, n)
                if (output != null) {
                    try {
                        output.write(buf, 0, n)
                    } catch (e: IOException) {
                        throw ModpackStorageException("Can't write ${entry.name}: ${e.message}", e)
                    }
                }
                context.ensureActive()
            }
        }
        if (entry.crc != -1L && crc.value != entry.crc) {
            throw BadModpackException("This modpack file is damaged.", "${entry.name} fails its CRC check")
        }
    }

    private suspend fun hashMods(zip: PackZip, overrides: Map<String, String>): List<OverrideMod> {
        val budget = Budget(limits.maxOverrideBytes)
        return overrides.filterKeys(::isModJar).map { (target, entryName) ->
            val entry = zip.getEntry(entryName)!!
            val digest = MessageDigest.getInstance("SHA-1")
            val before = budget.used
            stream(zip, entry, budget, output = null, digest = digest)
            OverrideMod(target, digest.digest().joinToString("") { "%02x".format(it) }, budget.used - before)
        }
    }

    private inline fun <T> open(pack: File, block: (PackZip) -> T): T {
        val zip = try {
            PackZip.open(pack)
        } catch (e: ZipException) {
            // Android 14+ also refuses to open zips with `..` or absolute entry names; that lands here too.
            throw BadModpackException("This file is not a modpack, or it is damaged.", "Can't open ${pack.name}: ${e.message}", e)
        } catch (e: IOException) {
            throw BadModpackException("Could not read this file.", "Can't open ${pack.name}: ${e.message}", e)
        }
        return zip.use(block)
    }

    private fun readIndex(zip: PackZip, entry: ZipEntry): String {
        if (entry.size > limits.maxIndexBytes) throw ModpackTooBigException("${entry.name} is ${entry.size} bytes")
        val bytes = try {
            zip.getInputStream(entry).use { it.readAtMost(limits.maxIndexBytes + 1) }
        } catch (e: IOException) {
            throw BadModpackException("This modpack file is damaged.", "Can't read ${entry.name}: ${e.message}", e)
        }
        if (bytes.size > limits.maxIndexBytes) throw ModpackTooBigException("${entry.name} is over ${limits.maxIndexBytes} bytes")
        return String(bytes, Charsets.UTF_8)
    }

    private fun InputStream.readAtMost(limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (total < limit) {
            val n = read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
        ContentJson.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw BadModpackException("This modpack file is damaged.", "Bad modpack index: ${e.message}", e)
    } catch (e: IllegalArgumentException) {
        throw BadModpackException("This modpack file is damaged.", "Bad modpack index: ${e.message}", e)
    }

    /** Later folders in [folders] win over earlier ones for the same target path. */
    private suspend fun overrides(zip: PackZip, folders: List<String>, skip: (String) -> Boolean = { false }): Map<String, String> {
        val context = currentCoroutineContext()
        val result = LinkedHashMap<String, String>()
        for (folder in folders) {
            val prefix = if (folder.isEmpty()) "" else "$folder/"
            for (name in zip.names) {
                context.ensureActive()
                if (!name.startsWith(prefix) || TechnicFormat.isZipJunk(name) || skip(name)) continue
                val target = SafePaths.relative(name.removePrefix(prefix), "modpack override path")
                if (isLauncherOwned(target)) continue
                result[target] = name
                if (result.size > limits.maxOverrideFiles) throw ModpackTooBigException("Over ${limits.maxOverrideFiles} override files")
            }
        }
        val declared = result.values.sumOf { zip.getEntry(it)!!.size.coerceAtLeast(0) }
        if (declared > limits.maxOverrideBytes) throw ModpackTooBigException("Overrides declare $declared bytes")
        return result
    }

    companion object {
        const val MRPACK_INDEX = "modrinth.index.json"
        const val PRISM_MRPACK_INDEX = "mrpack/modrinth.index.json"
        const val CF_MANIFEST = "manifest.json"
        const val MAX_ICON_BYTES = 1L shl 20
        private val ICON_EXTENSIONS = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ico")
        private val UNSUPPORTED_UIDS = setOf("com.mumfrey.liteloader")
        private const val MAX_PLAY_SECONDS = 100L * 365 * 24 * 3600
        private val LAUNCHER_OWNED = setOf(
            LaunchProfile.FILE_NAME,
            LaunchProfileStore.BASE_FILE_NAME,
            ModInfoStore.FILE_NAME,
            ManagedPacks.FILE_NAME,
            DefaultModpackImporter.BACKUP_DIR,
            DefaultModpackImporter.STAGE_DIR,
            DefaultModpackImporter.UPDATE_MARKER,
            UpdateJournal.DIR,
            InstanceIcon.FILE_NAME,
            InstanceRepositoryImpl.META_FILE,
        )

        /** True for a path the launcher keeps in the instance folder, which no pack may write or export. */
        fun isLauncherOwned(path: String): Boolean {
            val top = path.substringBefore('/')
            return top in LAUNCHER_OWNED || ('/' !in path && top.startsWith(DefaultModpackImporter.ICON_FILE + "."))
        }

        /** Where a Technic zip keeps its game files, next to bin/modpack.jar or bin/version.json naming the game and loader. */
        private fun technicBase(zip: PackZip) = zip.base(TechnicFormat.MODPACK_JAR) ?: zip.base(TechnicFormat.VERSION_JSON)

        /** True for a zip any reader branch accepts: an .mrpack, a Prism/MultiMC instance or a Technic zip, or a CurseForge zip, which gets its own message. */
        fun looksLikePack(file: File): Boolean = try {
            PackZip.open(file).use { zip ->
                zip.base(MRPACK_INDEX) != null || zip.base(CF_MANIFEST) != null || PackReader().prismCfg(zip) != null || technicBase(zip) != null
            }
        } catch (e: IOException) {
            false
        }

        fun isModJar(path: String) = path.startsWith("mods/") && path.endsWith(".jar") && path.count { it == '/' } == 1
    }
}

/**
 * A pack's zip, read by `/`-separated names since some Windows zip tools write `\`. Names a zip doesn't flag as
 * UTF-8 are read as CP437, as the zip format says, when they aren't valid UTF-8.
 */
internal class PackZip private constructor(private val zip: ZipFile) : Closeable {
    private val byName = LinkedHashMap<String, ZipEntry>().also { map ->
        for (e in zip.entries()) {
            val name = e.name.replace('\\', '/')
            if (!e.isDirectory && !name.endsWith("/")) map.putIfAbsent(name, e)
        }
    }

    /** File entries only. */
    val names: Set<String> get() = byName.keys

    /** The one folder all entries sit in, as when someone zips a pack's folder instead of what's inside it. */
    private val topFolder: String? = byName.keys.filterNot(TechnicFormat::isZipJunk)
        .map { it.substringBefore('/', "") }.distinct().singleOrNull()?.ifEmpty { null }?.plus("/")

    fun size(): Int = zip.size()
    fun getEntry(name: String): ZipEntry? = byName[name]
    fun getInputStream(entry: ZipEntry): InputStream = zip.getInputStream(entry)

    /** "" when [file] is at the root, the top folder when it is in there, else null. */
    fun base(file: String): String? = when {
        getEntry(file) != null -> ""
        topFolder != null && getEntry(topFolder + file) != null -> topFolder
        else -> null
    }

    override fun close() = zip.close()

    companion object {
        private val CP437: Charset = Charset.forName("IBM437")

        fun open(file: File): PackZip = try {
            of(ZipFile(file))
        } catch (e: ZipException) {
            of(ZipFile(file, CP437))
        } catch (e: IllegalArgumentException) {
            // Android's ZipFile checks the names only while listing them.
            of(ZipFile(file, CP437))
        }

        fun of(zip: ZipFile): PackZip = try {
            PackZip(zip)
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }
}

internal object PackLoaders {
    /** The keys of modrinth.index.json `dependencies` that name a loader. */
    fun fromMrpackKey(key: String): Loader? = when (key) {
        "fabric-loader" -> Loader.FABRIC
        "quilt-loader" -> Loader.QUILT
        "forge" -> Loader.FORGE
        "neoforge" -> Loader.NEOFORGE
        else -> null
    }

    fun mrpackKey(loader: Loader): String? = when (loader) {
        Loader.VANILLA -> null
        Loader.FABRIC -> "fabric-loader"
        Loader.QUILT -> "quilt-loader"
        Loader.FORGE -> "forge"
        Loader.NEOFORGE -> "neoforge"
    }
}

object ModpackFiles {
    /** A quick look for :app's incoming files: is this a zip the importer can read? */
    fun looksLikeModpack(file: File): Boolean = PackReader.looksLikePack(file)
}
