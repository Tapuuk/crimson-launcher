package com.phonelauncher.app

import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.core.model.DataPackFolder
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
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.io.File

class DataPackDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world(): Pair<FakeWorld, Instance> {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        return w to w.instances.create("Packs", "1.21.4", Loader.FABRIC, "0.16.9", null)
    }

    private fun FakeWorld.worldDir(game: Instance, folder: String) = File(paths.gameDir(game.id), "saves/$folder").apply { mkdirs() }

    private fun modsWithIds(vararg ids: String) = object : ModIndex {
        override suspend fun index(instance: Instance) = ids.map { ModIndexEntry("$it.jar", it, it.replaceFirstChar(Char::uppercase), emptyList(), emptyList()) }
        override suspend fun reindex(instance: Instance) = index(instance)
    }

    private val pack = RequiredMod(
        "Terralith",
        ModMetadata(
            ModSource.MODRINTH, projectId = "terralith", name = "Terralith", fileName = "terralith.zip",
            downloadUrl = "https://cdn.modrinth.com/data/terralith/terralith.zip", sha1 = "a".repeat(40), projectType = ProjectType.DATAPACK,
        ),
    )

    @Test
    fun withoutAGlobalDataPackModOnlyWorldsAreOffered() = runTest(dispatcher) {
        val (w, game) = world()
        w.worldDir(game, "Beta")
        w.worldDir(game, "Alpha")

        val targets = DataPackTargets(w.paths, modsWithIds("sodium", "openloader"), dispatcher).of(game)

        assertEquals(listOf("Alpha", "Beta"), targets.map { (it as DataPackTarget.World).folder })
    }

    @Test
    fun aModThatLoadsTheDatapacksFolderAddsAllWorldsFirst() = runTest(dispatcher) {
        val (w, game) = world()
        w.worldDir(game, "Survival")
        for ((id, path) in DataPackFolder.GLOBAL) {
            val targets = DataPackTargets(w.paths, modsWithIds("sodium", id), dispatcher).of(game)
            assertEquals(DataPackTarget.AllWorlds(id.replaceFirstChar(Char::uppercase), path), targets.first())
            assertEquals(DataPackTarget.World("Survival", "Survival"), targets[1])
        }
        val paxi = DataPackTargets(w.paths, modsWithIds("paxi"), dispatcher).of(game).first() as DataPackTarget.AllWorlds
        assertEquals("Paxi loads its own folder, not datapacks/", "config/paxi/datapacks", paxi.path)
    }

    @Test
    fun aNewInstanceWithNoWorldsAndNoModHasNowhereToPutThem() = runTest(dispatcher) {
        val (w, game) = world()
        assertTrue(DataPackTargets(w.paths, modsWithIds(), dispatcher).of(game).isEmpty())
    }

    @Test
    fun aBatchForAWorldPutsDataPacksInItsDatapacksFolder() = runTest(dispatcher) {
        val (w, game) = world()
        val survival = w.worldDir(game, "Survival")
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)

        downloads.run(game, listOf(pack), into = DataPackFolder.World("Survival"))

        val batch = downloads.batches.value.getValue(game.id)
        assertEquals(1, batch.downloaded)
        assertTrue(batch.failed.isEmpty())
        assertTrue(File(survival, "datapacks/terralith.zip").isFile)
        assertFalse(File(w.paths.gameDir(game.id), "datapacks/terralith.zip").exists())
        assertTrue(w.mods.installed(game).none { it.fileName == "terralith.zip" })
    }

    @Test
    fun aBatchForAllWorldsGoesIntoTheFolderTheModLoads() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)

        downloads.run(game, listOf(pack), into = DataPackFolder.Global("config/paxi/datapacks"))

        assertEquals(1, downloads.batches.value.getValue(game.id).downloaded)
        assertTrue(File(w.paths.gameDir(game.id), "config/paxi/datapacks/terralith.zip").isFile)
        assertFalse(File(w.paths.gameDir(game.id), "saves").exists())
    }

    private val terralith = ModProject(
        ModSource.MODRINTH, "terralith", "terralith", "Terralith", "Overworld generation", null, 1, null,
        emptyList(), emptySet(), listOf("1.21.4"),
    )

    private val packs = object : ModRepository {
        override val source = ModSource.MODRINTH
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(listOf(terralith), 0, 1)
        override suspend fun project(projectId: String) = terralith
        override suspend fun versions(projectId: String, instance: Instance) = listOf(pack.meta!!.copy(versionId = "v1", version = "2.5.8"))
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    @Test
    fun browseAsksWhichWorldAndDownloadsIntoTheChosenOne() = runTest(dispatcher) {
        val (w, game) = world()
        w.worldDir(game, "Creative")
        val survival = w.worldDir(game, "Survival")
        val sources = ModSources(listOf(packs))
        val vm = w.browse(
            game.id, sources, type = ProjectType.DATAPACK,
            downloads = w.downloads(sources, on = this),
            dataPackTargets = DataPackTargets(w.paths, modsWithIds("paxi"), dispatcher),
        )
        advanceUntilIdle()
        vm.toggle(vm.state.value.all.single())
        vm.openReview()
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(DataPackTarget.AllWorlds("Paxi", "config/paxi/datapacks"), s.dataPackTarget)
        assertEquals(listOf("Creative", "Survival"), s.dataPackTargets!!.filterIsInstance<DataPackTarget.World>().map { it.folder })

        vm.chooseDataPackTarget(DataPackTarget.World("Survival", "Survival"))
        vm.download()
        advanceUntilIdle()

        assertTrue(File(survival, "datapacks/terralith.zip").isFile)
        assertTrue(vm.state.value.selected.isEmpty())
    }

    @Test
    fun browseWithNowhereToPutDataPacksDoesNotDownload() = runTest(dispatcher) {
        val (w, game) = world()
        val sources = ModSources(listOf(packs))
        val downloads = w.downloads(sources, on = this)
        val vm = w.browse(game.id, sources, type = ProjectType.DATAPACK, downloads = downloads, dataPackTargets = DataPackTargets(w.paths, modsWithIds(), dispatcher))
        advanceUntilIdle()
        vm.toggle(vm.state.value.all.single())
        vm.openReview()
        advanceUntilIdle()

        assertEquals(emptyList<DataPackTarget>(), vm.state.value.dataPackTargets)
        vm.download()
        advanceUntilIdle()
        assertTrue(downloads.batches.value.isEmpty())
        assertTrue(vm.state.value.review != null)
    }
}
