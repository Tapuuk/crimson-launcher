package com.phonelauncher.content.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.phonelauncher.content.nbt.NamedTag
import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DataPacksTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()) } }
    }.toByteArray()

    private fun world(): Pair<WorldStore, String> {
        val store = WorldStore(tmp.root)
        File(store.savesDir, "W").apply { mkdirs(); File(this, "level.dat").writeText("x") }
        return store to "W"
    }

    private fun dir(store: WorldStore, folder: String, name: String = WorldDataPacks.DATAPACKS) = File(store.dir(folder), name)

    private fun folderPack(parent: File, name: String, description: String = "Red") =
        File(parent, name).apply { mkdirs(); File(this, "pack.mcmeta").writeText("""{"pack":{"description":"$description"}}""") }

    @Test
    fun addListToggleAndRemoveLikePrism() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        val mcmeta = """{"pack":{"pack_format":48,"description":"More trees"}}"""
        val added = packs.add(zip("pack.mcmeta" to mcmeta, "data/x/y.json" to "{}").inputStream(), "Trees.zip")
        assertEquals(DataPack("Trees.zip", folder = false, enabled = true, disabledInGame = false, added.sizeBytes, "More trees"), added)
        assertEquals("Trees (2).zip", packs.add(zip("pack.mcmeta" to mcmeta).inputStream(), "Trees.zip").name)

        File(folderPack(dir(store, folder), "Folder pack"), "pack.mcmeta")
            .writeText("""{"pack":{"description":[{"text":"Red "},{"text":"blocks","extra":["!"]}]}}""")
        File(dir(store, folder), "notes.txt").writeText("not a pack")
        assertEquals(listOf("Folder pack", "Trees (2).zip", "Trees.zip"), packs.list().map { it.name })
        assertEquals("Red blocks!", packs.list().first().description)

        packs.setEnabled("Trees.zip", false)
        assertTrue(File(dir(store, folder), "Trees.zip.disabled").isFile)
        assertEquals(false, packs.list().single { it.name == "Trees.zip" }.enabled)
        assertEquals("Trees (3).zip", packs.add(zip("pack.mcmeta" to mcmeta).inputStream(), "Trees.zip.disabled").name)
        packs.setEnabled("Trees.zip", true)
        assertTrue(File(dir(store, folder), "Trees.zip").isFile)

        assertEquals(File(dir(store, folder), "Folder pack"), packs.fileOf("Folder pack"))
        assertThrows(IllegalArgumentException::class.java) { packs.fileOf("../level.dat") }
    }

    @Test
    fun aFolderPackIsTurnedOffByMovingItOutOfDatapacks() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        folderPack(dir(store, folder), "Rocks")
        packs.setEnabled("Rocks", false)
        assertFalse(File(dir(store, folder), "Rocks").exists())
        assertFalse(File(dir(store, folder), "Rocks.disabled").exists())
        assertTrue(File(dir(store, folder, WorldDataPacks.DISABLED_FOLDERS), "Rocks/pack.mcmeta").isFile)
        assertEquals(listOf(false), packs.list().map { it.enabled })
        assertEquals(File(dir(store, folder, WorldDataPacks.DISABLED_FOLDERS), "Rocks"), packs.fileOf("Rocks"))

        packs.setEnabled("Rocks", true)
        assertTrue(File(dir(store, folder), "Rocks/pack.mcmeta").isFile)
        assertEquals(listOf(true), packs.list().map { it.enabled })
    }

    @Test
    fun aFolderNamedDisabledInDatapacksStillLoadsSoItListsAsOnAndTurnsOffForReal() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        folderPack(dir(store, folder), "Old.disabled")
        assertEquals(listOf("Old" to true), packs.list().map { it.name to it.enabled })
        packs.setEnabled("Old", false)
        assertFalse(File(dir(store, folder), "Old.disabled").exists())
        assertTrue(File(dir(store, folder, WorldDataPacks.DISABLED_FOLDERS), "Old").isDirectory)
    }

    @Test
    fun packsTheWorldTurnedOffInLevelDatShowAsDisabledInGame() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        packs.add(zip("pack.mcmeta" to "{}").inputStream(), "Trees.zip")
        packs.add(zip("pack.mcmeta" to "{}").inputStream(), "Ores.zip")
        folderPack(dir(store, folder), "Rocks")
        val dataPacks = Tag.Compound().apply {
            this["Enabled"] = Tag.List(8, listOf(Tag.Str("vanilla"), Tag.Str("file/Ores.zip")))
            this["Disabled"] = Tag.List(8, listOf(Tag.Str("file/Trees.zip"), Tag.Str("file/Rocks")))
        }
        val root = Tag.Compound().apply { this["Data"] = Tag.Compound().apply { this["DataPacks"] = dataPacks } }
        Nbt.writeFile(NamedTag("", root), File(store.dir(folder), "level.dat"), gzip = true)

        assertEquals(
            listOf("Ores.zip" to false, "Rocks" to true, "Trees.zip" to true),
            packs.list().map { it.name to it.disabledInGame },
        )
        assertTrue(packs.list().all { it.enabled })
    }

    @Test
    fun linksAreNeverFollowed() {
        val (store, folder) = world()
        val outside = tmp.newFolder("outside")
        folderPack(outside, "Secret")
        File(outside, "Loose.zip").writeBytes(zip("pack.mcmeta" to "{}"))

        val datapacks = dir(store, folder).apply { mkdirs() }
        Files.createSymbolicLink(File(datapacks, "Linked").toPath(), File(outside, "Secret").toPath())
        Files.createSymbolicLink(File(datapacks, "Linked.zip").toPath(), File(outside, "Loose.zip").toPath())
        val packs = store.dataPacks(folder)
        assertEquals(emptyList<DataPack>(), packs.list())
        assertThrows(IOException::class.java) { packs.fileOf("Linked") }
        assertThrows(IOException::class.java) { packs.setEnabled("Linked.zip", false) }

        datapacks.deleteRecursively()
        Files.createSymbolicLink(datapacks.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { packs.list() }
        assertThrows(IOException::class.java) { packs.add(zip("pack.mcmeta" to "{}").inputStream(), "New.zip") }
        assertEquals(setOf("Secret", "Loose.zip"), outside.list().orEmpty().toSet())

        val linkedWorld = File(store.savesDir, "Linked world")
        Files.createSymbolicLink(linkedWorld.toPath(), File(store.savesDir, folder).toPath())
        assertThrows(IOException::class.java) { store.dataPacks("Linked world").list() }
    }

    @Test
    fun aFolderPackSizeStopsAtTheDepthCap() {
        val (store, folder) = world()
        var deep = folderPack(dir(store, folder), "Deep")
        File(deep, "top.bin").writeBytes(ByteArray(10))
        repeat(40) { deep = File(deep, "d").apply { mkdirs() } }
        File(deep, "bottom.bin").writeBytes(ByteArray(1000))
        val size = store.dataPacks(folder).list().single().sizeBytes
        assertTrue("size $size", size in 10..999)
    }

    @Test
    fun aZipWithoutPackMcmetaIsRefusedAndLeavesNothingBehind() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        assertEquals(null, assertThrows(NotADataPackException::class.java) { packs.add(zip("readme.txt" to "hi").inputStream(), "Junk.zip") }.nestedIn)
        assertEquals(null, assertThrows(NotADataPackException::class.java) { packs.add("not a zip".byteInputStream(), "Junk.zip") }.nestedIn)
        val deep = assertThrows(NotADataPackException::class.java) {
            packs.add(zip("Trees/pack.mcmeta" to "{}", "Trees/data/x.json" to "{}").inputStream(), "Trees.zip")
        }
        assertEquals("Trees", deep.nestedIn)
        assertTrue(dir(store, folder).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun anOversizedOrBrokenPackMcmetaOnlyLosesTheDescription() {
        val (store, folder) = world()
        val packs = store.dataPacks(folder)
        val big = """{"pack":{"description":"${"x".repeat(70 * 1024)}"}}"""
        packs.add(zip("pack.mcmeta" to big).inputStream(), "Big.zip")
        packs.add(zip("pack.mcmeta" to "[".repeat(60_000)).inputStream(), "Nested.zip")
        folderPack(dir(store, folder), "Broken", description = "\"")
        assertEquals(listOf(null, null, null), packs.list().map { it.description })
    }

    @Test
    fun resetIconRemovesItButNotWhileTheGameHasTheWorldOpen() {
        val (store, folder) = world()
        val icon = File(store.dir(folder), "icon.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val lock = File(store.dir(folder), "session.lock").apply { writeText("x") }
        RandomAccessFile(lock, "rw").channel.use { channel ->
            channel.lock().use {
                assertThrows(WorldInUseException::class.java) { store.resetIcon(folder) }
                assertTrue(icon.isFile)
            }
        }
        store.resetIcon(folder)
        assertFalse(icon.exists())
        assertEquals(null, store.read(folder)?.icon)
        store.resetIcon(folder)
    }
}
