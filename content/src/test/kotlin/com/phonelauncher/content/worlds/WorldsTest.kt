package com.phonelauncher.content.worlds

import com.phonelauncher.content.worlds.WorldStore.Companion.KEEP_BACKUPS
import com.phonelauncher.content.nbt.NamedTag
import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class WorldsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(name: String) = javaClass.classLoader!!.getResourceAsStream("worlds/$name")!!.readBytes()

    /** A world as the 26.3 server wrote it: seed in data/minecraft/world_gen_settings.dat. */
    private fun world263(store: WorldStore, folder: String = "Fixture World"): File =
        File(store.savesDir, folder).apply {
            mkdirs()
            File(this, "level.dat").writeBytes(fixture("level-26.3.dat"))
            File(this, "data/minecraft").mkdirs()
            File(this, WorldStore.WORLD_GEN_26).writeBytes(fixture("world_gen_settings-26.3.dat"))
            File(this, "region").mkdirs()
            File(this, "region/r.0.0.mca").writeBytes(ByteArray(4096) { it.toByte() })
            File(this, "session.lock").writeText("☃")
        }

    private fun world1204(store: WorldStore, folder: String = "Old World"): File =
        File(store.savesDir, folder).apply {
            mkdirs()
            File(this, "level.dat").writeBytes(fixture("level-1.20.4.dat"))
            File(this, "icon.png").writeBytes(byteArrayOf(1, 2, 3))
        }

    @Test
    fun nbtRoundTripsRealLevelDatByteForByte() {
        for (name in listOf("level-26.3.dat", "level-1.20.4.dat")) {
            val raw = GZIPInputStream(fixture(name).inputStream()).readBytes()
            val root = Nbt.read(raw.inputStream())
            val out = ByteArrayOutputStream().also { Nbt.write(root, it) }.toByteArray()
            assertArrayEquals(name, raw, out)
        }
        val gen = Nbt.read(fixture("world_gen_settings-26.3.dat").let { GZIPInputStream(it.inputStream()) })
        assertEquals(8675309L, gen.tag.compound("data")!!.long("seed"))
    }

    @Test
    fun aListWithoutSizesSkipsTheWalkAndSizeOfDoesIt() {
        val store = WorldStore(tmp.root)
        world263(store)
        val w = store.list(sizes = false).single()
        assertEquals("Fixture World", w.name)
        assertNull(w.sizeBytes)
        assertEquals(store.list().single().sizeBytes, store.sizeOf(w.folder))
    }

    @Test
    fun readsNameModeSeedAndVersionFrom26World() {
        val store = WorldStore(tmp.root)
        world263(store)
        val w = store.list().single()
        assertEquals("Fixture World", w.folder)
        assertEquals("Fixture World", w.name)
        assertEquals(GameMode.SURVIVAL, w.gameMode)
        assertEquals(8675309L, w.seed)
        assertEquals("26.3", w.versionName)
        assertFalse(w.hardcore)
        assertTrue(w.lastPlayedEpochMs!! > 1_700_000_000_000)
        assertTrue(w.sizeBytes!! > 4096)
        assertNull(w.icon)
    }

    @Test
    fun readsSeedFromWorldGenSettingsAndHardcoreFrom120World() {
        val store = WorldStore(tmp.root)
        world1204(store)
        val w = store.read("Old World")!!
        assertEquals("Old World", w.name)
        assertEquals(-4172144997902289642L, w.seed)
        assertEquals("1.20.4", w.versionName)
        assertTrue(w.hardcore)
        assertTrue(w.icon!!.isFile)
    }

    @Test
    fun readsRandomSeedFromPre116Worlds() {
        val store = WorldStore(tmp.root)
        val dir = File(store.savesDir, "Legacy").apply { mkdirs() }
        val data = Tag.Compound().apply {
            this["LevelName"] = Tag.Str("Legacy ☃")
            this["RandomSeed"] = Tag.Long(42L)
            this["GameType"] = Tag.Int(1)
            this["LastPlayed"] = Tag.Long(1_500_000_000_000)
            this["hardcore"] = Tag.Byte(0)
        }
        Nbt.writeFile(NamedTag("", Tag.Compound().apply { this["Data"] = data }), File(dir, "level.dat"), gzip = true)
        val w = store.read("Legacy")!!
        assertEquals("Legacy ☃", w.name)
        assertEquals(42L, w.seed)
        assertEquals(GameMode.CREATIVE, w.gameMode)
        assertNull(w.versionName)
    }

    @Test
    fun aWorldWithAnUnreadableLevelDatStillCopies() {
        val store = WorldStore(tmp.root)
        File(store.savesDir, "Broken/region").mkdirs()
        File(store.savesDir, "Broken/level.dat").writeText("nope")
        File(store.savesDir, "Broken/region/r.0.0.mca").writeBytes(byteArrayOf(1, 2, 3))
        val folder = store.copy("Broken", "Broken copy")
        assertEquals("Broken copy", folder)
        assertEquals("nope", File(store.savesDir, "Broken copy/level.dat").readText())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(store.savesDir, "Broken copy/region/r.0.0.mca").readBytes())
        assertEquals("Broken copy", store.read("Broken copy")!!.name)
    }

    @Test
    fun backupRefusesAWorldARestoreCouldNotTakeBack() {
        val many = WorldStore(tmp.root, maxEntries = 5)
        world263(many)
        assertThrows(WorldTooLargeException::class.java) { many.backup("Fixture World") }
        assertTrue(many.backups().isEmpty())

        val big = WorldStore(tmp.root, maxUnzippedBytes = 1024)
        assertThrows(WorldTooLargeException::class.java) { big.backup("Fixture World") }
        assertTrue(big.backups().isEmpty())

        // Region files barely compress, so only writing the zip shows it is over the zip limit.
        File(tmp.root, "saves/Fixture World/region/r.0.0.mca").writeBytes(ByteArray(4096).also { java.util.Random(1).nextBytes(it) })
        val bigZip = WorldStore(tmp.root, maxZipBytes = 1024)
        assertThrows(WorldTooLargeException::class.java) { bigZip.backup("Fixture World") }
        assertTrue(bigZip.backups().isEmpty())
        assertTrue(bigZip.launcherBackupsDir.listFiles().orEmpty().isEmpty())

        val fits = WorldStore(tmp.root)
        val backup = fits.backup("Fixture World")
        fits.delete("Fixture World")
        assertEquals("Fixture World", fits.restore(backup))
    }

    @Test
    fun brokenLevelDatStillListsSoItCanBeDeleted() {
        val store = WorldStore(tmp.root)
        File(store.savesDir, "Broken").mkdirs()
        File(store.savesDir, "Broken/level.dat").writeText("nope")
        val w = store.list().single()
        assertFalse(w.readable)
        store.delete("Broken")
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun renameChangesLevelNameButKeepsEveryOtherTag() {
        val store = WorldStore(tmp.root)
        val dir = world1204(store)
        val before = Nbt.readFile(File(dir, "level.dat")).tag.compound("Data")!!.entries.keys.toList()
        store.rename("Old World", "Renamed ✓")
        assertEquals("Renamed ✓", store.read("Old World")!!.name)
        assertEquals(before, Nbt.readFile(File(dir, "level.dat")).tag.compound("Data")!!.entries.keys.toList())
        assertEquals(-4172144997902289642L, store.read("Old World")!!.seed)
    }

    @Test
    fun copyMakesANewFolderWithTheNewName() {
        val store = WorldStore(tmp.root)
        world263(store)
        val copy = store.copy("Fixture World", "Fixture World")
        assertEquals("Fixture World (2)", copy)
        val w = store.read(copy)!!
        assertEquals(8675309L, w.seed)
        assertFalse(File(store.savesDir, "$copy/session.lock").exists())
        assertEquals(2, store.list().size)
    }

    @Test
    fun backupZipReimportsAndRestores() {
        var now = 1_763_500_000_000L
        val store = WorldStore(tmp.root) { now }
        world263(store)
        val backup = store.backup("Fixture World")
        assertTrue(backup.file.name.endsWith("_Fixture World.zip"))
        assertEquals("Fixture World", backup.worldFolder)
        val names = ZipInputStream(backup.file.inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue(names.contains("Fixture World/level.dat"))
        assertFalse(names.any { it.endsWith("session.lock") })
        assertEquals(listOf(backup.file), store.backups().map { it.file })

        val imported = backup.file.inputStream().use { store.import(it, "fallback") }
        assertEquals("Fixture World (2)", imported)
        assertEquals(8675309L, store.read(imported)!!.seed)
        assertArrayEquals(
            File(store.savesDir, "Fixture World/region/r.0.0.mca").readBytes(),
            File(store.savesDir, "$imported/region/r.0.0.mca").readBytes(),
        )

        store.rename("Fixture World", "Changed")
        now += 60_000
        assertEquals("Fixture World", store.restore(backup))
        assertEquals("Fixture World", store.read("Fixture World")!!.name)
        assertEquals("the replaced world is kept as a backup", 2, store.backups().size)
        assertFalse(store.savesDir.listFiles()!!.any { it.name.startsWith(".import") })
    }

    @Test
    fun importsZipWithLevelDatAtTheRootUnderItsLevelName() {
        val store = WorldStore(tmp.root)
        val zip = ByteArrayOutputStream().also { b ->
            ZipOutputStream(b).use { z ->
                z.putNextEntry(ZipEntry("level.dat")); z.write(fixture("level-1.20.4.dat")); z.closeEntry()
                z.putNextEntry(ZipEntry("region/r.0.0.mca")); z.write(ByteArray(10)); z.closeEntry()
            }
        }.toByteArray()
        assertEquals("Old World", store.import(zip.inputStream(), "x"))
        assertTrue(File(store.savesDir, "Old World/region/r.0.0.mca").isFile)
    }

    @Test
    fun rejectsZipSlipAndZipsWithoutAWorld() {
        val store = WorldStore(tmp.root)
        fun zipOf(vararg entries: String) = ByteArrayOutputStream().also { b ->
            ZipOutputStream(b).use { z -> entries.forEach { z.putNextEntry(ZipEntry(it)); z.write(fixture("level-26.3.dat")); z.closeEntry() } }
        }.toByteArray()
        runCatching { store.import(zipOf("../evil/level.dat").inputStream(), "x") }.also { assertTrue(it.isFailure) }
        runCatching { store.import(zipOf("readme.txt").inputStream(), "x") }.also { assertTrue(it.exceptionOrNull() is WorldFormatException) }
        assertFalse(File(tmp.root, "evil").exists())
        assertTrue(store.savesDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun folderNamesAreMadeSafe() {
        assertEquals("a_b_c", WorldStore.safeFolderName("a/b:c"))
        assertEquals("World", WorldStore.safeFolderName(".."))
        assertEquals("World", WorldStore.safeFolderName("   "))
        assertEquals("hidden", WorldStore.safeFolderName("..hidden"))
    }

    private fun gzipNbt(body: java.io.DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { out ->
        java.util.zip.GZIPOutputStream(out).use { gz -> java.io.DataOutputStream(gz).apply { writeByte(10); writeUTF(""); body() }.flush() }
    }.toByteArray()

    @Test
    fun hostileLevelDatIsRejectedWithoutAllocatingAndListsAsUnreadable() {
        val hugeList = gzipNbt { writeByte(9); writeUTF("Data"); writeByte(10); writeInt(200_000_000) }
        val hugeArray = gzipNbt { writeByte(12); writeUTF("Data"); writeInt(Int.MAX_VALUE) }
        val deep = gzipNbt { repeat(600) { writeByte(10); writeUTF("x") } }
        val bomb = ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { gz ->
                java.io.DataOutputStream(gz).apply { writeByte(10); writeUTF(""); writeByte(7); writeUTF("b"); writeInt(40 shl 20) }
                gz.write(ByteArray(40 shl 20))
            }
        }.toByteArray()
        val store = WorldStore(tmp.root)
        for ((name, bytes) in listOf("list" to hugeList, "array" to hugeArray, "deep" to deep, "bomb" to bomb)) {
            File(store.savesDir, name).apply { mkdirs() }.resolve("level.dat").writeBytes(bytes)
            val failure = runCatching { Nbt.readFile(File(store.savesDir, "$name/level.dat")) }.exceptionOrNull()
            assertTrue("$name: $failure", failure is java.io.IOException)
        }
        assertTrue(store.list().none { it.readable })
        assertEquals(4, store.list().size)
    }

    @Test
    fun backupsKeepTheNewestFivePerWorldAndNeverTouchAWorldWhoseNameEndsInANumber() {
        val now = 1_700_000_000_000L
        val store = WorldStore(tmp.root) { now }
        world1204(store, "World")
        world1204(store, "World (2)")
        val other = (1..3).map { store.backup("World (2)") }
        repeat(7) { store.backup("World") }
        assertEquals(WorldStore.KEEP_BACKUPS, store.backups().count { it.worldFolder == "World" })
        assertEquals(other.map { it.file.name }.toSet(), store.backups().filter { it.worldFolder == "World (2)" }.map { it.file.name }.toSet())
        assertEquals(3, other.map { it.file.name }.toSet().size)
        assertTrue(store.backups().all { it.file.name.matches(Regex("""\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_World( \(2\))?\.zip""")) })

        File(store.savesDir, "World (2)/marker").writeText("current")
        assertEquals("World (2)", store.restore(other.first()))
        assertFalse(File(store.savesDir, "World (2)/marker").exists())
        assertTrue(File(store.savesDir, "World/level.dat").isFile)
    }

    @Test
    fun pruningNeverTouchesTheGamesOwnBackups() {
        var now = 1_700_000_000_000L
        val store = WorldStore(tmp.root) { now }
        world1204(store, "World")
        val games = File(store.backupsDir, "2020-01-01_00-00-00_World.zip").apply { writeBytes(store.backup("World").file.readBytes()) }
        repeat(KEEP_BACKUPS + 3) { now += 1_000; store.backup("World") }
        assertTrue(games.isFile)
        val listed = store.backups().filter { it.worldFolder == "World" }
        assertEquals(KEEP_BACKUPS, listed.count { it.byLauncher })
        assertEquals(listOf(games), listed.filterNot { it.byLauncher }.map { it.file })
        assertTrue(listed.filter { it.byLauncher }.all { it.file.parentFile == store.launcherBackupsDir })
    }

    @Test
    fun theRestoreDialogKnowsWhichBackupARestoreDeletes() {
        var now = 1_700_000_000_000L
        val store = WorldStore(tmp.root) { now }
        world1204(store, "World")
        val games = File(store.backupsDir, "2020-01-01_00-00-00_World.zip").apply { writeBytes(store.backup("World").file.readBytes()) }
        repeat(KEEP_BACKUPS - 1) { now += 1_000; store.backup("World") }
        val before = store.backups()
        val gameBackup = before.single { it.file == games }
        val oldestOwn = before.filter { it.byLauncher }.minBy { it.createdAtEpochMs }
        assertTrue(WorldStore.droppedByRestore(before, before.first { it.byLauncher }, worldExists = true).isEmpty())
        assertTrue(WorldStore.droppedByRestore(before, gameBackup, worldExists = false).isEmpty())
        val dropped = WorldStore.droppedByRestore(before, gameBackup, worldExists = true)
        assertEquals(listOf(oldestOwn.file), dropped.map { it.file })
        now += 60_000
        store.restore(gameBackup)
        assertFalse(oldestOwn.file.exists())
        assertTrue(before.filter { it != oldestOwn }.all { it.file.isFile })
    }

    @Test
    fun restoringTheOldestBackupKeepsItWhileTheRestoreRuns() {
        var now = 1_700_000_000_000L
        val store = WorldStore(tmp.root) { now }
        world1204(store, "World")
        val oldest = store.backup("World")
        repeat(WorldStore.KEEP_BACKUPS - 1) { now += 1_000; store.backup("World") }
        now += 60_000
        assertEquals("World", store.restore(oldest))
        assertTrue(oldest.file.isFile)
    }

    @Test
    fun aWorldTheGameHasOpenIsNotTouched() {
        val store = WorldStore(tmp.root)
        world1204(store, "World")
        val lock = File(store.savesDir, "World/session.lock").apply { writeText("☃") }
        java.io.RandomAccessFile(lock, "rw").channel.use { channel ->
            channel.lock().use {
                assertTrue(store.inUse("World"))
                for (op in listOf<() -> Unit>({ store.backup("World") }, { store.delete("World") }, { store.rename("World", "x") })) {
                    assertTrue(runCatching(op).exceptionOrNull() is WorldInUseException)
                }
            }
        }
        assertFalse(store.inUse("World"))
    }

    @Test
    fun aWorldMovedAsideByAnInterruptedRestoreGoesBack() {
        val store = WorldStore(tmp.root)
        File(store.savesDir, ".replaced-1700000000000-My World").apply { mkdirs(); File(this, "level.dat").writeText("x") }
        world1204(store, "Kept")
        File(store.savesDir, ".replaced-1700000000001-Kept").mkdirs()
        store.sweepStaging()
        assertEquals(setOf("My World", "Kept"), store.savesDir.list()!!.toSet())
        assertTrue(File(store.savesDir, "My World/level.dat").isFile)
    }

    @Test
    fun manyEmptyCompoundsHitTheTagCap() {
        val bytes = gzipNbt { repeat(200_000) { writeByte(10); writeUTF(""); writeByte(0) } }
        val failure = runCatching { Nbt.read(GZIPInputStream(bytes.inputStream())) }.exceptionOrNull()
        assertTrue("$failure", failure is java.io.IOException && failure.message!!.contains("too many tags"))
    }

    @Test
    fun restoreSwapsTheWorldInAndLeavesNoStagingBehind() {
        var now = 1_700_000_000_000L
        val store = WorldStore(tmp.root) { now }
        world1204(store)
        val backup = store.backup("Old World")
        File(store.savesDir, "Old World/new.txt").writeText("after the backup")
        now += 1_000
        assertEquals("Old World", store.restore(backup))
        assertFalse(File(store.savesDir, "Old World/new.txt").exists())
        assertEquals(listOf("Old World"), store.savesDir.list()!!.toList())
        File(store.savesDir, ".import-1-2/root").mkdirs()
        store.sweepStaging()
        assertEquals(listOf("Old World"), store.savesDir.list()!!.toList())
    }

    @Test
    fun linksInAWorldAreNeverFollowed() {
        val store = WorldStore(tmp.root)
        val world = world1204(store, "Home")
        val outside = tmp.newFolder("outside").apply { File(this, "secret.txt").writeText("private") }
        val secret = File(outside, "secret.txt")
        Files.createSymbolicLink(File(world, "dir-link").toPath(), outside.toPath())
        Files.createSymbolicLink(File(world, "file-link").toPath(), secret.toPath())

        assertEquals(File(world, "level.dat").length() + 3, store.read("Home")!!.sizeBytes)
        val zipped = ByteArrayOutputStream().also { store.export("Home", it) }.toByteArray()
        val names = ZipInputStream(zipped.inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue(names.toString(), names.none { "link" in it || "secret" in it })
        assertTrue(store.backups().isEmpty())
        val backup = store.backup("Home")
        val backedUp = ZipInputStream(backup.file.inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue(backedUp.toString(), backedUp.none { "link" in it || "secret" in it })

        val copy = store.copy("Home", "Home copy")
        assertFalse(File(store.savesDir, "$copy/dir-link").exists())
        assertFalse(File(store.savesDir, "$copy/file-link").exists())

        store.delete("Home")
        assertFalse(world.exists())
        assertEquals("private", secret.readText())
    }

    @Test
    fun aWorldFolderThatIsALinkIsDeletedWithoutTouchingItsTarget() {
        val store = WorldStore(tmp.root)
        val elsewhere = world1204(WorldStore(tmp.newFolder("other")), "Real")
        store.savesDir.mkdirs()
        Files.createSymbolicLink(File(store.savesDir, "Alias").toPath(), elsewhere.toPath())
        store.delete("Alias")
        assertFalse(Files.exists(File(store.savesDir, "Alias").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(File(elsewhere, "level.dat").isFile)
    }

    @Test
    fun aLockThatCantBeCheckedCountsAsInUse() {
        val store = WorldStore(tmp.root)
        val world = world1204(store, "Locked")
        val lock = File(world, "session.lock").apply { writeText("x") }
        assertTrue(lock.setWritable(false))
        try {
            assertTrue(store.inUse("Locked"))
        } finally {
            lock.setWritable(true)
        }
    }
}
