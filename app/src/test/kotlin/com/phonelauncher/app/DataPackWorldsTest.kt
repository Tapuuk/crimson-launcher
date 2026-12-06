package com.phonelauncher.app

import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.app.ui.instance.packs.PacksEvent
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.OutputStream

/** The Data packs page shows one world at a time, like Prism's per-world page, and the project page follows the same world. */
class DataPackWorldsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world(): Pair<FakeWorld, Instance> {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        return w to w.instances.create("Packs", "1.21.4", Loader.FABRIC, "0.16.9", null)
    }

    private fun modsWithIds(vararg ids: String) = object : ModIndex {
        override suspend fun index(instance: Instance) = ids.map { ModIndexEntry("$it.jar", it, it.replaceFirstChar(Char::uppercase), emptyList(), emptyList()) }
        override suspend fun reindex(instance: Instance) = index(instance)
    }

    private fun FakeWorld.game(game: Instance) = paths.gameDir(game.id)

    private fun FakeWorld.packIn(game: Instance, folder: String, name: String) =
        File(game(game), "$folder/$name").apply { parentFile.mkdirs(); writeText("pack") }

    /** Picked files are plain paths here. */
    private val files = object : LocalFiles {
        override fun displayName(uri: String) = File(uri).name
        override suspend fun copyInto(uri: String, dir: File, maxBytes: Long) = File(uri).copyTo(File(dir.apply { mkdirs() }, File(uri).name))
        override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = error("not used")
    }

    private fun FakeWorld.page(game: Instance, targets: DataPackTargets) =
        PacksViewModel(
            game.id, ContentKind.DATA_PACKS, instances, mods, paths, files, edits, modIndex, ModSources(listOf(modRepo)), ModLocks(paths, dispatcher), contexts,
            downloads(ModSources(listOf(modRepo))), dispatcher, targets,
        )

    @Test
    fun thePageCountsPacksInEveryWorldAndTheGlobalFolder() = runTest(dispatcher) {
        val (w, game) = world()
        assertNull("no worlds and no folder hides the page", DataPackTargets.count(w.game(game)))
        File(w.game(game), "saves/Empty").mkdirs()
        assertEquals(0, DataPackTargets.count(w.game(game)))
        w.packIn(game, "saves/Survival/datapacks", "a.zip")
        w.packIn(game, "saves/Survival/datapacks", "b.zip.disabled")
        w.packIn(game, "datapacks", "c.zip")
        w.packIn(game, "saves/Survival/datapacks", "notes.txt")
        w.packIn(game, "config/paxi/datapacks", "d.zip")
        assertEquals(4, DataPackTargets.count(w.game(game)))
    }

    @Test
    fun thePageListsOneWorldAndSwitchesToAnother() = runTest(dispatcher) {
        val (w, game) = world()
        w.packIn(game, "saves/Creative/datapacks", "creative.zip")
        w.packIn(game, "saves/Survival/datapacks", "survival.zip")
        val targets = DataPackTargets(w.paths, modsWithIds(), dispatcher)
        val vm = w.page(game, targets)
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(listOf("Creative", "Survival"), s.dataPackTargets!!.map { (it as DataPackTarget.World).folder })
        assertEquals(DataPackTarget.World("Creative", "Creative"), s.dataPackTarget)
        assertEquals(listOf("creative.zip"), s.packs.map { it.pack.fileName })

        vm.chooseDataPackTarget(DataPackTarget.World("Survival", "Survival"))
        advanceUntilIdle()
        assertEquals(listOf("survival.zip"), vm.state.value.packs.map { it.pack.fileName })

        vm.setEnabled("survival.zip", false)
        advanceUntilIdle()
        assertTrue(File(w.game(game), "saves/Survival/datapacks/survival.zip.disabled").isFile)
        assertTrue(File(w.game(game), "saves/Creative/datapacks/creative.zip").isFile)

        val picked = File(tmp.newFolder(), "added.zip").apply {
            java.util.zip.ZipOutputStream(outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write("{}".toByteArray()) }
        }
        vm.addFiles(listOf(picked.path))
        advanceUntilIdle()
        assertTrue(File(w.game(game), "saves/Survival/datapacks/added.zip").isFile)
        assertEquals(listOf("added.zip", "survival.zip"), vm.state.value.packs.map { it.pack.fileName })
        assertEquals("Browse opens on the world the page showed", DataPackTarget.World("Survival", "Survival"), targets.preferred(game.id, vm.state.value.dataPackTargets!!))
    }

    @Test
    fun theGlobalFolderIsListedWithAModAndWhenItAlreadyHoldsPacks() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Survival").mkdirs()
        w.packIn(game, "datapacks", "everywhere.zip")

        w.packIn(game, "config/paxi/datapacks", "paxi.zip")

        val withMod = w.page(game, DataPackTargets(w.paths, modsWithIds("paxi"), dispatcher))
        advanceUntilIdle()
        assertEquals(
            "Paxi's own folder, then datapacks/, which it loads too",
            listOf(DataPackTarget.AllWorlds("Paxi", "config/paxi/datapacks"), DataPackTarget.AllWorlds("Paxi", "datapacks"), DataPackTarget.World("Survival", "Survival")),
            withMod.state.value.dataPackTargets,
        )
        assertEquals(listOf("paxi.zip"), withMod.state.value.packs.map { it.pack.fileName })
        withMod.chooseDataPackTarget(DataPackTarget.AllWorlds("Paxi", "datapacks"))
        advanceUntilIdle()
        assertEquals(listOf("everywhere.zip"), withMod.state.value.packs.map { it.pack.fileName })

        val targets = DataPackTargets(w.paths, modsWithIds(), dispatcher)
        val withoutMod = w.page(game, targets)
        advanceUntilIdle()
        assertEquals(DataPackTarget.AllWorlds(null), withoutMod.state.value.dataPackTargets!!.first())
        assertFalse("Browse doesn't offer a folder nothing loads", targets.of(game).any { it is DataPackTarget.AllWorlds })
    }

    @Test
    fun anInstanceWithNoWorldsShowsNothingToPick() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = w.page(game, DataPackTargets(w.paths, modsWithIds(), dispatcher))
        advanceUntilIdle()
        assertEquals(emptyList<DataPackTarget>(), vm.state.value.dataPackTargets)
        assertTrue(vm.state.value.packs.isEmpty())
    }

    private val terralith = ModProject(
        ModSource.MODRINTH, "terralith", "terralith", "Terralith", "Overworld generation", null, 1, null,
        emptyList(), emptySet(), listOf("1.21.4"),
    )
    private val version = ModMetadata(
        ModSource.MODRINTH, projectId = "terralith", name = "Terralith", fileName = "terralith.zip", versionId = "v1", version = "2.5.8",
        downloadUrl = "https://cdn.modrinth.com/data/terralith/terralith.zip", sha1 = "a".repeat(40),
    )
    private val packs = object : ModRepository {
        override val source = ModSource.MODRINTH
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(listOf(terralith), 0, 1)
        override suspend fun project(projectId: String) = terralith
        override suspend fun versions(projectId: String, instance: Instance) = listOf(version)
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private fun FakeWorld.detail(game: Instance, targets: DataPackTargets) = ModDetailViewModel(
        game.id, "terralith", ModSource.MODRINTH, ProjectType.DATAPACK, instances, ModSources(listOf(packs)), compat, compatHistory,
        contexts, mods, modIndex, edits, dispatcher, targets,
    )

    @Test
    fun theProjectPageShowsInstalledForThePackInTheChosenWorld() = runTest(dispatcher) {
        val (w, game) = world()
        w.packIn(game, "saves/Creative/datapacks", "terralith.zip")
        File(w.game(game), "saves/Survival").mkdirs()
        val targets = DataPackTargets(w.paths, modsWithIds(), dispatcher)
        targets.pick(game.id, DataPackTarget.World("Survival", "Survival"))
        val vm = w.detail(game, targets)
        advanceUntilIdle()

        assertEquals(DataPackTarget.World("Survival", "Survival"), vm.state.value.dataPackTarget)
        assertNull(vm.state.value.installedFile)

        vm.chooseDataPackTarget(DataPackTarget.World("Creative", "Creative"))
        advanceUntilIdle()
        assertEquals("terralith.zip", vm.state.value.installedFile)

        vm.remove()
        advanceUntilIdle()
        assertNull(vm.state.value.installedFile)
        assertFalse(File(w.game(game), "saves/Creative/datapacks/terralith.zip").exists())
    }

    @Test
    fun theProjectPageLeavesAPackInAWorldTheGameHasOpen() = runTest(dispatcher) {
        val (w, game) = world()
        val pack = w.packIn(game, "saves/Creative/datapacks", "terralith.zip")
        val targets = DataPackTargets(w.paths, modsWithIds(), dispatcher)
        val vm = w.detail(game, targets)
        val busy = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.busy.collect { busy += it } }
        advanceUntilIdle()
        assertEquals("terralith.zip", vm.state.value.installedFile)

        java.io.RandomAccessFile(File(pack.parentFile.parentFile, "session.lock"), "rw").use { raf ->
            raf.channel.lock().use {
                vm.remove()
                advanceUntilIdle()
            }
        }
        assertTrue(pack.isFile)
        assertEquals(listOf(true), busy)
        assertEquals("terralith.zip", vm.state.value.installedFile)
    }

    @Test
    fun installingIntoAWorldShowsInstalled() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Survival").mkdirs()
        val vm = w.detail(game, DataPackTargets(w.paths, modsWithIds(), dispatcher))
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        assertEquals("terralith.zip", vm.state.value.installedFile)
        assertTrue(File(w.game(game), "saves/Survival/datapacks/terralith.zip").isFile)
    }

    @Test
    fun installingForAllWorldsWithPaxiPutsThePackInPaxisFolder() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Survival").mkdirs()
        val vm = w.detail(game, DataPackTargets(w.paths, modsWithIds("paxi"), dispatcher))
        advanceUntilIdle()
        assertEquals(DataPackTarget.AllWorlds("Paxi", "config/paxi/datapacks"), vm.state.value.dataPackTarget)

        vm.install()
        advanceUntilIdle()

        assertEquals("terralith.zip", vm.state.value.installedFile)
        assertTrue(File(w.game(game), "config/paxi/datapacks/terralith.zip").isFile)
        assertFalse(File(w.game(game), "datapacks/terralith.zip").exists())
    }

    @Test
    fun aLinkedWorldIsNotOffered() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Real").mkdirs()
        java.nio.file.Files.createSymbolicLink(File(w.game(game), "saves/Linked").toPath(), tmp.newFolder("elsewhere").toPath())

        val targets = DataPackTargets(w.paths, modsWithIds(), dispatcher).of(game)

        assertEquals(listOf(DataPackTarget.World("Real", "Real")), targets)
    }

    @Test
    fun aModListThatFailsToLoadStillLeavesTheWorldsAndThePage() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Survival").mkdirs()
        val broken = object : ModIndex {
            override suspend fun index(instance: Instance): List<ModIndexEntry> = throw java.io.IOException("unreadable jar")
            override suspend fun reindex(instance: Instance) = index(instance)
        }
        val vm = w.detail(game, DataPackTargets(w.paths, broken, dispatcher))
        advanceUntilIdle()

        assertFalse(vm.state.value.error)
        assertEquals(listOf("v1"), vm.state.value.versions.map { it.versionId })
        assertEquals(listOf(DataPackTarget.World("Survival", "Survival")), vm.state.value.dataPackTargets)
    }

    @Test
    fun openingThePickerFindsAWorldMadeSinceThePageOpened() = runTest(dispatcher) {
        val (w, game) = world()
        File(w.game(game), "saves/Old").mkdirs()
        val vm = w.detail(game, DataPackTargets(w.paths, modsWithIds(), dispatcher))
        advanceUntilIdle()
        w.packIn(game, "saves/New/datapacks", "terralith.zip")

        vm.refreshDataPackTargets()
        advanceUntilIdle()

        assertEquals(listOf("New", "Old"), vm.state.value.dataPackTargets!!.map { (it as DataPackTarget.World).folder }.sorted())
        vm.chooseDataPackTarget(DataPackTarget.World("New", "New"))
        advanceUntilIdle()
        assertEquals("terralith.zip", vm.state.value.installedFile)
    }

    private fun zip(text: String): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        java.util.zip.ZipOutputStream(out).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write("""{"pack":{"description":"$text"}}""".toByteArray()); z.closeEntry() }
    }.toByteArray()

    private fun sha1(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

}
