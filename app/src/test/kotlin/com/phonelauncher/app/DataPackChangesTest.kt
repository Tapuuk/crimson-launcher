package com.phonelauncher.app

import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.packs.PacksEvent
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.phonelauncher.content.nbt.NamedTag
import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Changes the Data packs page makes to a world's packs: locked like the Worlds page, and only to real packs. */
class DataPackChangesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class Page(val w: FakeWorld, val game: Instance, val vm: PacksViewModel, val events: MutableList<PacksEvent>) {
        val packs get() = File(w.paths.gameDir(game.id), "saves/Survival/datapacks")
    }

    private val files = object : LocalFiles {
        override fun displayName(uri: String) = File(uri).name
        override suspend fun copyInto(uri: String, dir: File, maxBytes: Long) = File(uri).copyTo(File(dir.apply { mkdirs() }, File(uri).name))
        override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = error("not used")
    }

    private val noMods = object : ModIndex {
        override suspend fun index(instance: Instance) = emptyList<com.phonelauncher.core.model.ModIndexEntry>()
        override suspend fun reindex(instance: Instance) = index(instance)
    }

    private fun zip(f: File, vararg names: String) = f.apply {
        parentFile.mkdirs()
        ZipOutputStream(outputStream()).use { z -> names.forEach { z.putNextEntry(ZipEntry(it)); z.write("{}".toByteArray()); z.closeEntry() } }
    }

    private suspend fun TestScope.page(): Page {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val game = w.instances.create("Packs", "1.21.4", Loader.FABRIC, "0.16.9", null)
        val gameDir = w.paths.gameDir(game.id)
        val datapacks = File(gameDir, "saves/Survival/datapacks")
        File(gameDir, "saves/Survival").mkdirs()
        zip(File(datapacks, "loot.zip"), "pack.mcmeta")
        File(datapacks, "Towers").mkdirs()
        File(datapacks, "Towers/pack.mcmeta").writeText("""{"pack":{"description":"Tall towers"}}""")
        val vm = PacksViewModel(
            game.id, ContentKind.DATA_PACKS, w.instances, w.mods, w.paths, files, w.edits, w.modIndex, ModSources(listOf(w.modRepo)), ModLocks(w.paths, dispatcher), w.contexts,
            w.downloads(ModSources(listOf(w.modRepo))), dispatcher, DataPackTargets(w.paths, noMods, dispatcher),
        )
        val events = mutableListOf<PacksEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events += it } }
        advanceUntilIdle()
        assertEquals(DataPackTarget.World("Survival", "Survival"), vm.state.value.dataPackTarget)
        return Page(w, game, vm, events)
    }

    private val Page.world get() = File(w.paths.gameDir(game.id), "saves/Survival")
    private fun Page.pack(name: String) = vm.state.value.packs.single { it.pack.fileName == name }.pack

    @Test
    fun aWorldsFolderPackIsMovedOutOfTheGamesSightToTurnOff() = runTest(dispatcher) {
        val p = page()
        assertEquals("Tall towers", p.pack("Towers").description)

        p.vm.setEnabled(listOf("Towers", "loot.zip"), false)
        advanceUntilIdle()

        assertFalse(File(p.packs, "Towers").exists())
        assertTrue(File(p.world, "datapacks.disabled/Towers/pack.mcmeta").isFile)
        assertTrue(File(p.packs, "loot.zip.disabled").isFile)
        assertFalse(p.pack("Towers").enabled)
        assertFalse(p.pack("loot.zip").enabled)

        p.vm.setEnabled("Towers", true)
        advanceUntilIdle()
        assertTrue(File(p.packs, "Towers/pack.mcmeta").isFile)
        assertTrue(p.pack("Towers").enabled)
        assertTrue(p.events.isEmpty())
    }

    @Test
    fun nothingChangesInAWorldWhileTheGameRuns() = runTest(dispatcher) {
        val p = page()
        val picked = zip(File(tmp.newFolder(), "new.zip"), "pack.mcmeta")
        p.w.gameProcessAlive = true

        p.vm.setEnabled("loot.zip", false)
        advanceUntilIdle()
        p.vm.remove(listOf("loot.zip"))
        advanceUntilIdle()
        p.vm.addFiles(listOf(picked.path))
        advanceUntilIdle()

        assertTrue(File(p.packs, "loot.zip").isFile)
        assertFalse(File(p.packs, "new.zip").exists())
        assertEquals(List(3) { PacksEvent.Busy(gameRunning = true) }, p.events)
        assertTrue("the switch goes back", p.pack("loot.zip").enabled)
        assertTrue("the removed row comes back", p.vm.state.value.removing.isEmpty())
    }

    @Test
    fun nothingChangesInAWorldTheGameHasOpen() = runTest(dispatcher) {
        val p = page()
        fun whileOpen(action: () -> Unit) = RandomAccessFile(File(p.world, "session.lock"), "rw").use { raf ->
            raf.channel.lock().use { action(); dispatcher.scheduler.advanceUntilIdle() }
        }
        whileOpen { p.vm.setEnabled("loot.zip", false) }
        whileOpen { p.vm.remove(listOf("Towers")) }
        whileOpen { p.vm.addFiles(listOf(zip(File(tmp.newFolder(), "new.zip"), "pack.mcmeta").path)) }

        assertTrue(File(p.packs, "loot.zip").isFile)
        assertTrue(File(p.packs, "Towers").isDirectory)
        assertFalse(File(p.packs, "new.zip").exists())
        assertEquals(List(3) { PacksEvent.Busy(gameRunning = true) }, p.events)

        p.vm.setEnabled("loot.zip", false)
        advanceUntilIdle()
        assertTrue("once the game lets go of the world it works", File(p.packs, "loot.zip.disabled").isFile)
    }

    @Test
    fun aChangeIsRefusedWhileAnotherEditHoldsTheInstance() = runTest(dispatcher) {
        val p = page()
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch { p.w.edits.edit(p.game.id, EditKind.CONTENT) { release.await() } }
        advanceUntilIdle()

        p.vm.setEnabled("loot.zip", false)
        advanceUntilIdle()
        assertTrue(File(p.packs, "loot.zip").isFile)
        assertEquals(listOf(PacksEvent.Busy(gameRunning = false)), p.events)
        release.complete(Unit)
    }

    @Test
    fun removeMovesAFolderPackToTheTrashAndUndoPutsItBack() = runTest(dispatcher) {
        val p = page()
        p.vm.remove(listOf("Towers"))
        advanceUntilIdle()
        val removed = p.vm.pendingUndo.value!!
        assertTrue("the Undo lives in the ViewModel, not a one-shot event", p.events.isEmpty())
        assertFalse(File(p.packs, "Towers").exists())

        p.vm.undo(removed.batch)
        assertEquals(null, p.vm.pendingUndo.value)
        advanceUntilIdle()
        assertTrue(File(p.packs, "Towers/pack.mcmeta").isFile)
        assertTrue(p.pack("Towers").enabled)
    }

    @Test
    fun addTakesOnlyZipsWithPackMcmetaAtTheTop() = runTest(dispatcher) {
        val p = page()
        val dir = tmp.newFolder()
        val good = zip(File(dir, "good.zip"), "pack.mcmeta", "data/x/function/a.mcfunction")
        val nested = zip(File(dir, "nested.zip"), "Pack/pack.mcmeta")
        val mod = zip(File(dir, "mod.zip"), "fabric.mod.json")
        val text = File(dir, "notes.txt").apply { writeText("hi") }

        p.vm.addFiles(listOf(good, mod, text).map { it.path })
        advanceUntilIdle()
        assertEquals(setOf("good.zip", "loot.zip", "Towers"), p.packs.list()!!.toSet())
        assertEquals(listOf(PacksEvent.Added(1), PacksEvent.NotADataPack(nestedIn = null)), p.events)

        p.events.clear()
        p.vm.addFiles(listOf(nested.path))
        advanceUntilIdle()
        assertEquals(listOf(PacksEvent.NotADataPack(nestedIn = "Pack")), p.events)
        assertEquals(setOf("good.zip", "loot.zip", "Towers"), p.packs.list()!!.toSet())
    }

    @Test
    fun aPackTheWorldDisabledShowsDisabledInTheGame() = runTest(dispatcher) {
        val p = page()
        val disabled = Tag.Compound().apply { this["Disabled"] = Tag.List(8, listOf(Tag.Str("file/loot.zip"))) }
        val root = Tag.Compound().apply { this["Data"] = Tag.Compound().apply { this["DataPacks"] = disabled } }
        Nbt.writeFile(NamedTag("", root), File(p.world, "level.dat"), gzip = true)
        p.vm.refresh()
        advanceUntilIdle()

        val label = "Disabled in the game"
        val rows = p.vm.state.value.packs.associate { it.pack.fileName to it.item(disabledInGameLabel = label).version }
        assertEquals(mapOf("loot.zip" to label, "Towers" to "Tall towers"), rows)
        assertTrue("the switch still shows it in datapacks/", p.pack("loot.zip").enabled)
    }
}
