package com.phonelauncher.content.worlds

import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class GameMode { SURVIVAL, CREATIVE, ADVENTURE, SPECTATOR }

data class WorldInfo(
    /** The folder under saves/; quick play and every action use this, not [name]. */
    val folder: String,
    val name: String,
    val gameMode: GameMode?,
    val hardcore: Boolean,
    val lastPlayedEpochMs: Long?,
    val seed: Long?,
    val versionName: String?,
    val sizeBytes: Long?,
    val icon: File?,
    /** False when level.dat is missing or unreadable; the folder still lists so it can be deleted. */
    val readable: Boolean = true,
)

/** [byLauncher]: made by this launcher, in its own folder; only those are ever pruned, never the game's own. */
data class WorldBackup(val file: File, val createdAtEpochMs: Long, val sizeBytes: Long, val byLauncher: Boolean = false) {
    /** The world folder the backup came from, from vanilla's `<yyyy-MM-dd_HH-mm-ss>_<folder>.zip` name. */
    val worldFolder: String get() = file.nameWithoutExtension.drop(TIMESTAMP_LENGTH + 1)

    companion object {
        const val TIMESTAMP_LENGTH = 19
    }
}

class WorldFormatException(message: String) : IOException(message)

class NotEnoughSpaceException : IOException("Not enough free space")

/** The world is over what a restore or import accepts, so a zip of it could never be put back. */
class WorldTooLargeException : IOException("The world is too large to back up")

/** The game has this world open: it holds a lock on the world's session.lock. */
class WorldInUseException : IOException("The world is open in the game")

private class LimitedInput(input: InputStream, private var left: Long) : java.io.FilterInputStream(input) {
    override fun read(): Int = super.read().also { if (it >= 0) take(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) take(it.toLong()) }

    private fun take(n: Long) {
        left -= n
        if (left < 0) throw WorldFormatException("The zip is too large")
    }
}

/**
 * The worlds of one instance: `saves/` plus `backups/`, the folder the game's own "Make backup" writes to.
 * All calls do disk work; run them off the main thread.
 */
class WorldStore(
    private val gameDir: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxUnzippedBytes: Long = MAX_UNZIPPED_BYTES,
    private val maxZipBytes: Long = MAX_ZIP_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val savesDir = File(gameDir, "saves")
    val backupsDir = File(gameDir, "backups")
    val launcherBackupsDir = File(backupsDir, LAUNCHER_BACKUPS)

    /** Without [sizes] each world's [WorldInfo.sizeBytes] is null, which skips walking every file of every world. */
    fun list(sizes: Boolean = true): List<WorldInfo> =
        savesDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .map { read(it, sizes) }
            .sortedWith(compareByDescending<WorldInfo> { it.lastPlayedEpochMs ?: 0L }.thenBy { it.name.lowercase() })

    fun read(folder: String, sizes: Boolean = true): WorldInfo? = dir(folder).takeIf { it.isDirectory }?.let { read(it, sizes) }

    /** The bytes of every file in the world. */
    fun sizeOf(folder: String): Long = walkWorld(dir(folder)).filter { it.isFile }.sumOf { it.length() }

    private fun read(dir: File, sizes: Boolean): WorldInfo {
        val size = if (sizes) walkWorld(dir).filter { it.isFile }.sumOf { it.length() } else null
        val icon = File(dir, ICON).takeIf { it.isFile }
        val data = readLevel(dir)
            ?: return WorldInfo(dir.name, dir.name, null, false, null, null, null, size, icon, readable = false)
        val hardcore = data.long("hardcore") ?: data.compound("difficulty_settings")?.long("hardcore")
        return WorldInfo(
            folder = dir.name,
            name = data.string("LevelName")?.takeIf { it.isNotBlank() } ?: dir.name,
            gameMode = data.long("GameType")?.toInt()?.let { GameMode.entries.getOrNull(it) },
            hardcore = hardcore == 1L,
            lastPlayedEpochMs = data.long("LastPlayed")?.takeIf { it > 0 },
            seed = seedOf(dir, data),
            versionName = data.compound("Version")?.string("Name"),
            sizeBytes = size,
            icon = icon,
        )
    }

    private fun readLevel(dir: File): Tag.Compound? = runCatching { Nbt.readFile(File(dir, LEVEL_DAT)).tag.compound("Data") }.getOrNull()

    /** Before 1.16 `Data.RandomSeed`; 1.16 to 1.21 `Data.WorldGenSettings.seed`; 26.x moved it to its own file. */
    private fun seedOf(dir: File, data: Tag.Compound): Long? =
        data.compound("WorldGenSettings")?.long("seed")
            ?: data.long("RandomSeed")
            ?: runCatching { Nbt.readFile(File(dir, WORLD_GEN_26)).tag.compound("data")?.long("seed") }.getOrNull()

    /** Sets the name the game shows; the folder keeps its name, as the game's own Edit World does. */
    fun rename(folder: String, newName: String) {
        checkNotInUse(folder)
        val file = File(dir(folder), LEVEL_DAT)
        val root = Nbt.readFile(file)
        val data = root.tag.compound("Data") ?: throw WorldFormatException("level.dat has no Data")
        data["LevelName"] = Tag.Str(newName.trim())
        Nbt.writeFile(root, file, gzip = true)
    }

    /** Copies the world to a new folder and names the copy [newName]. Returns the new folder. */
    fun copy(folder: String, newName: String): String {
        val source = dir(folder)
        checkNotInUse(folder)
        val target = File(savesDir, uniqueFolder(newName))
        try {
            walkWorld(source).forEach { f ->
                if (f.name == SESSION_LOCK) return@forEach
                val out = File(target, f.relativeTo(source).path)
                if (f.isDirectory) out.mkdirs() else f.copyTo(out)
            }
            if (readLevel(target) != null) rename(target.name, newName)
        } catch (e: IOException) {
            removeTree(target)
            throw e
        }
        return target.name
    }

    /** Removes the world's icon; the game takes a new one the next time the world is played. */
    fun resetIcon(folder: String) {
        checkNotInUse(folder)
        val icon = File(dir(folder), ICON)
        if (icon.exists() && !icon.delete()) throw IOException("Could not remove the icon of $folder")
    }

    /** The world's data packs; change them only while [inUse] is false. */
    fun dataPacks(folder: String): WorldDataPacks = WorldDataPacks(gameDir, folder)

    /** Throws [WorldInUseException] while the game has [folder] open. */
    fun checkNotInUse(folder: String) {
        if (inUse(folder)) throw WorldInUseException()
    }

    fun delete(folder: String) {
        checkNotInUse(folder)
        val d = dir(folder)
        if (!removeTree(d)) throw IOException("Could not delete ${d.name}")
    }

    /** Zips the world into [launcherBackupsDir] under the game's own naming, keeping the newest [KEEP_BACKUPS] of each world there. */
    fun backup(folder: String): WorldBackup = backup(folder, keep = null)

    /**
     * A second taken already moves the stamp on, so every file stays `<stamp>_<folder>.zip` and maps back to
     * its world; a " (n)" suffix would be read as part of the folder name. [keep] is never pruned.
     */
    private fun backup(folder: String, keep: File?): WorldBackup {
        val source = dir(folder)
        if (!source.isDirectory) throw IOException("No world $folder")
        checkNotInUse(folder)
        val size = checkRestorable(folder)
        launcherBackupsDir.mkdirs()
        ensureSpace(launcherBackupsDir, size)
        var time = clock()
        var target = File(launcherBackupsDir, "${stampOf(time)}_$folder.zip")
        while (target.exists()) {
            time += 1_000
            target = File(launcherBackupsDir, "${stampOf(time)}_$folder.zip")
        }
        val tmp = File(launcherBackupsDir, ".${target.name}.tmp")
        try {
            tmp.outputStream().use { zip(source, it) }
            if (tmp.length() > maxZipBytes) throw WorldTooLargeException()
            if (!tmp.renameTo(target)) throw IOException("Could not write $target")
        } finally {
            tmp.delete()
        }
        prunable(backups(), folder, target, keep).drop(KEEP_BACKUPS - 1).forEach { it.file.delete() }
        return WorldBackup(target, time, target.length(), byLauncher = true)
    }

    /**
     * Throws [WorldTooLargeException] when a zip of the world would hold more files or bytes than [restore] and
     * [import] accept. Returns the world's size in bytes.
     */
    fun checkRestorable(folder: String): Long {
        var entries = 0
        var bytes = 0L
        walkWorld(dir(folder)).forEach { f ->
            if (f.name == SESSION_LOCK) return@forEach
            entries++
            if (f.isFile) bytes += f.length()
        }
        if (entries > maxEntries || bytes > maxUnzippedBytes) throw WorldTooLargeException()
        return bytes
    }

    /** The game's backups and the launcher's, newest first. */
    fun backups(): List<WorldBackup> = (zipsIn(backupsDir, byLauncher = false) + zipsIn(launcherBackupsDir, byLauncher = true))
        .sortedByDescending { it.createdAtEpochMs }

    private fun zipsIn(dir: File, byLauncher: Boolean) =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".zip") && STAMP.matchesAt(f.name, 0) }.orEmpty()
            .map { f -> WorldBackup(f, stampTime(f.name) ?: f.lastModified(), f.length(), byLauncher) }

    /**
     * Puts a backup back. When its world still exists, it is replaced; the current world is kept as a
     * backup first, so a restore can be undone. Returns the world's folder.
     */
    fun restore(backup: WorldBackup): String {
        val folder = safeFolderName(backup.worldFolder)
        val existing = File(savesDir, folder)
        if (existing.isDirectory) checkNotInUse(folder)
        val staged = backup.file.inputStream().use { extract(it) }
        if (!existing.isDirectory) return place(staged, folder)
        val aside = File(savesDir, "$ASIDE_PREFIX${clock()}-$folder")
        try {
            backup(folder, keep = backup.file)
            if (!existing.renameTo(aside)) throw IOException("Could not replace $folder")
        } catch (e: Exception) {
            stagingOf(staged).deleteRecursively()
            throw e
        }
        try {
            place(staged, folder)
        } catch (e: Exception) {
            aside.renameTo(existing)
            throw e
        }
        removeTree(aside)
        return folder
    }

    /** Imports a world zip (the world folder at its root, or level.dat at its root). Returns the new folder. */
    fun import(input: InputStream, fallbackName: String): String {
        val staged = extract(input)
        val name = runCatching { Nbt.readFile(File(staged, LEVEL_DAT)).tag.compound("Data")?.string("LevelName") }.getOrNull()
        val base = staged.name.takeUnless { it == STAGED_ROOT } ?: name?.takeIf { it.isNotBlank() } ?: fallbackName
        return place(staged, uniqueFolder(base))
    }

    /**
     * Cleans up after an interrupted import or restore; call before any world work starts. A world moved aside
     * by a restore that never put its replacement in place goes back to its folder.
     */
    fun sweepStaging() {
        savesDir.listFiles { f -> f.name.startsWith(STAGING_PREFIX) }.orEmpty().forEach { it.deleteRecursively() }
        savesDir.listFiles { f -> f.name.startsWith(ASIDE_PREFIX) }.orEmpty().forEach { aside ->
            val folder = aside.name.removePrefix(ASIDE_PREFIX).substringAfter('-')
            val home = File(savesDir, folder)
            if (folder.isNotEmpty() && !home.exists()) aside.renameTo(home) else removeTree(aside)
        }
        // Backups were first written straight into backups/, so its leftovers are this launcher's too.
        listOf(backupsDir, launcherBackupsDir).forEach { dir ->
            dir.listFiles { f -> f.name.startsWith(".") && f.name.endsWith(".tmp") }.orEmpty().forEach { it.delete() }
        }
    }

    /** True while the game has the world open; checked before anything reads or changes the world. */
    fun inUse(folder: String): Boolean {
        val lock = File(dir(folder), SESSION_LOCK)
        if (!lock.isFile) return false
        return try {
            RandomAccessFile(lock, "rw").channel.use { channel ->
                val held = channel.tryLock() ?: return true
                held.release()
                false
            }
        } catch (e: OverlappingFileLockException) {
            true
        } catch (e: IOException) {
            true
        }
    }

    fun deleteBackup(backup: WorldBackup) {
        val parent = backup.file.parentFile?.canonicalFile
        if (parent != backupsDir.canonicalFile && parent != launcherBackupsDir.canonicalFile) throw IOException("Not a backup")
        if (!backup.file.delete()) throw IOException("Could not delete ${backup.file.name}")
    }

    /** Writes the world as a zip with its folder at the root, the layout [import] and other launchers read. */
    fun export(folder: String, output: OutputStream) {
        checkNotInUse(folder)
        zip(dir(folder), output)
    }

    fun dir(folder: String): File {
        require(folder.isNotEmpty() && folder != "." && folder != ".." && '/' !in folder && '\\' !in folder && '\u0000' !in folder) {
            "Bad world folder"
        }
        return File(savesDir, folder)
    }

    private fun zip(source: File, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            walkWorld(source).forEach { f ->
                if (f.name == SESSION_LOCK) return@forEach
                val rel = f.relativeTo(source).invariantSeparatorsPath
                val name = if (rel.isEmpty()) "${source.name}/" else "${source.name}/$rel" + if (f.isDirectory) "/" else ""
                zip.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                if (f.isFile) f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** Unzips into a staging folder and returns the folder holding level.dat. */
    private fun extract(input: InputStream): File {
        val staging = File(savesDir, "$STAGING_PREFIX${clock()}-${System.nanoTime()}")
        val root = File(staging, STAGED_ROOT).apply { mkdirs() }
        val rootPath = root.canonicalPath + File.separator
        val limit = minOf(maxUnzippedBytes, savesDir.usableSpace - FREE_SPACE_RESERVE)
        var total = 0L
        var entries = 0
        try {
            ZipInputStream(LimitedInput(input, maxZipBytes).buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++entries > maxEntries) throw WorldFormatException("The zip has more than $maxEntries files")
                    val out = File(root, e.name)
                    if (!out.canonicalPath.startsWith(rootPath) && out.canonicalPath + File.separator != rootPath) {
                        throw WorldFormatException("Unsafe path in zip: ${e.name}")
                    }
                    if (e.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = zip.read(buf)
                                if (r < 0) break
                                total += r
                                if (total > maxUnzippedBytes) throw WorldFormatException("World is larger than ${maxUnzippedBytes shr 30} GB")
                                if (total > limit) throw NotEnoughSpaceException()
                                o.write(buf, 0, r)
                            }
                        }
                    }
                }
            }
            val level = root.walkTopDown().maxDepth(MAX_LEVEL_DEPTH).filter { it.isFile && it.name == LEVEL_DAT }
                .minByOrNull { it.relativeTo(root).path.count { c -> c == File.separatorChar } }
                ?: throw WorldFormatException("No level.dat in the zip")
            return level.parentFile!!
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    /** The world's files and folders without following or listing a symbolic link, so a link can't reach files outside it. */
    private fun walkWorld(root: File): Sequence<File> =
        if (root.isLink()) emptySequence() else root.walkTopDown().onEnter { !it.isLink() }.filterNot { it.isLink() }

    /** Deletes [f] and what is under it; a symbolic link is removed itself, never what it points to. */
    private fun removeTree(f: File): Boolean {
        if (!f.isLink() && f.isDirectory) f.listFiles().orEmpty().forEach { removeTree(it) }
        return try {
            Files.deleteIfExists(f.toPath())
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun File.isLink() = Files.isSymbolicLink(toPath())

    private fun stagingOf(worldDir: File) = generateSequence(worldDir) { it.parentFile }.first { it.parentFile == savesDir }

    private fun place(worldDir: File, folder: String): String {
        val staging = stagingOf(worldDir)
        val target = File(savesDir, folder)
        try {
            if (!worldDir.renameTo(target)) throw IOException("Could not move the world into saves/")
            File(target, SESSION_LOCK).delete()
        } finally {
            staging.deleteRecursively()
        }
        return folder
    }

    private fun uniqueFolder(name: String): String {
        val base = safeFolderName(name)
        if (!File(savesDir, base).exists()) return base
        var n = 2
        while (File(savesDir, "$base ($n)").exists()) n++
        return "$base ($n)"
    }

    private fun ensureSpace(dir: File, bytes: Long) {
        if (dir.usableSpace - FREE_SPACE_RESERVE < bytes) throw NotEnoughSpaceException()
    }

    private fun stampOf(time: Long) = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date(time))

    private fun stampTime(fileName: String): Long? =
        runCatching { SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).parse(fileName.take(WorldBackup.TIMESTAMP_LENGTH))?.time }.getOrNull()

    companion object {
        const val LEVEL_DAT = "level.dat"
        const val SESSION_LOCK = "session.lock"
        const val ICON = "icon.png"
        const val WORLD_GEN_26 = "data/minecraft/world_gen_settings.dat"
        const val KEEP_BACKUPS = 5
        const val LAUNCHER_BACKUPS = "launcher"
        private const val STAGED_ROOT = "root"
        private const val STAGING_PREFIX = ".import-"
        private const val ASIDE_PREFIX = ".replaced-"
        private const val MAX_ENTRIES = 100_000
        private const val MAX_ZIP_BYTES = 4L shl 30
        private const val FREE_SPACE_RESERVE = 256L shl 20
        private const val MAX_LEVEL_DEPTH = 3
        private const val MAX_UNZIPPED_BYTES = 8L shl 30
        private val STAMP = Regex("""\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_""")
        private val ILLEGAL = Regex("""[/\\:*?"<>|\u0000-\u001f]""")

        /**
         * The launcher's backups that restoring [restoring] deletes: the backup taken of the current world first
         * pushes the oldest past [KEEP_BACKUPS]. [worldExists] is false when there is no current world to back up.
         */
        fun droppedByRestore(backups: List<WorldBackup>, restoring: WorldBackup, worldExists: Boolean): List<WorldBackup> =
            if (!worldExists) emptyList()
            else prunable(backups, safeFolderName(restoring.worldFolder), null, restoring.file).drop(KEEP_BACKUPS - 1)

        private fun prunable(backups: List<WorldBackup>, folder: String, made: File?, keep: File?) =
            backups.filter { it.byLauncher && it.worldFolder == folder && it.file != made && it.file != keep }
                .sortedByDescending { it.createdAtEpochMs }

        /** A folder name the game and every filesystem accept; the game's own rule replaces the same characters. */
        fun safeFolderName(name: String): String {
            val cleaned = name.replace(ILLEGAL, "_").trim().trim('.').trim().take(80)
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "World" else cleaned
        }
    }
}
