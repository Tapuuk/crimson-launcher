package com.phonelauncher.app

import com.phonelauncher.app.domain.BatchFailure
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.SearchSort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Selecting several mods from Modrinth's recorded "sodium" search for Fabric 1.21.4, then one Download. */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseQueueTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val fixtures = File("../content/src/test/resources/fixtures/modrinth")
    private val json = Json { ignoreUnknownKeys = true }
    private val queries = mutableListOf<ModSearchQuery>()

    private val recorded = object : ModRepository {
        override val source = ModSource.MODRINTH
        private val response by lazy { json.decodeFromString(ModrinthApi.SearchResponse.serializer(), fixtures.resolve("search_sodium_1214.json").readText()) }
        private val newest by lazy {
            json.decodeFromString(ListSerializer(ModrinthApi.Version.serializer()), fixtures.resolve("versions_sodium_1214.json").readText())
                .associateBy { it.projectId }
        }

        override suspend fun search(query: ModSearchQuery): ModSearchPage {
            queries += query
            val hits = response.hits.map { hit ->
                ModrinthRepository.toProject(hit).copy(dependencies = newest[hit.projectId]?.let(ModrinthRepository::dependencies).orEmpty())
            }
            return ModSearchPage(hits, 0, response.totalHits)
        }

        override suspend fun project(projectId: String): ModProject =
            ModrinthRepository.toProject(response.hits.single { it.projectId == projectId })

        override suspend fun versions(projectId: String, instance: Instance) =
            listOfNotNull(newest[projectId]?.let { ModrinthRepository.toMetadata(it, ProjectType.MOD) })

        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private suspend fun TestScope.world(): Pair<FakeWorld, Instance> {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        return w to w.instances.create("Sodium", "1.21.4", Loader.FABRIC, "0.16.9", null)
    }

    // Downloads run on the test's own scope: advanceUntilIdle doesn't wait for background work alone.
    private fun TestScope.browse(w: FakeWorld, game: Instance, checker: CompatChecker = w.compat): BrowseViewModel {
        val sources = ModSources(listOf(recorded))
        return w.browse(game.id, sources, checker = checker, downloads = w.downloads(sources, checker, on = this))
    }

    /** Works like the app's checker for searches; the jar scan refuses the files [refuse] picks, as a missing dependency. */
    private fun FakeWorld.scanning(refuse: (File, CompatContext) -> Boolean) = object : CompatChecker {
        override suspend fun quick(meta: ModMetadata, ctx: CompatContext) = compat.quick(meta, ctx)
        override suspend fun deep(jar: File, ctx: CompatContext) =
            if (refuse(jar, ctx)) CompatVerdict(Level.BROKEN, listOf(MISSING_SODIUM), emptyList()) else CompatVerdict(Level.WORKS, emptyList(), emptyList())
    }

    @Test
    fun threeSelectedModsInstallAsThreeFilesAfterOneDownload() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = browse(w, game)
        advanceUntilIdle()
        val picks = listOf(SODIUM, CORE_SHADER_SUPPORT, VIDEO_SETTINGS_BUTTON)
        picks.forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }
        assertEquals(3, vm.state.value.selected.size)

        vm.openReview()
        advanceUntilIdle()
        val review = vm.state.value.review!!
        assertEquals(picks, review.entries.map { it.project.projectId })
        assertTrue(review.dependencies.isEmpty())

        vm.download()
        advanceUntilIdle()
        val files = w.mods.installed(game).map { it.fileName }.sorted()
        assertEquals(
            listOf(
                "bsvsb-fabric-4.0.0-alpha.0.jar",
                "sodium-fabric-0.6.13+mc1.21.4.jar",
                "sodiumcoreshadersupport-1.4.0-mc1.21.4-sodium0.6.13-fabric.jar",
            ),
            files,
        )
        val batch = vm.state.value.batch
        assertTrue(batch == null || (batch.finished && batch.failed.isEmpty()))
        assertTrue(vm.state.value.selected.isEmpty())
        vm.closeReview()
        assertEquals(null, vm.state.value.review)
        assertTrue(vm.state.value.all.filter { it.project.projectId in picks }.all { it.installed })
    }

    @Test
    fun reviewAddsRequiredModsOnceAndDownloadsThemToo() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = browse(w, game)
        advanceUntilIdle()
        listOf(SODIUM_EXTRA, REESES_OPTIONS).forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }

        vm.openReview()
        advanceUntilIdle()
        val review = vm.state.value.review!!
        assertEquals(listOf("Sodium"), review.dependencies.map { it.title })
        assertEquals(3, review.downloads.size)

        vm.download()
        advanceUntilIdle()
        assertEquals(3, w.mods.installed(game).size)
    }

    @Test
    fun requiredModsAreInPlaceBeforeTheModsThatNeedThemAreScanned() = runTest(dispatcher) {
        val (w, game) = world()
        val checker = w.scanning { jar, ctx ->
            !jar.name.startsWith("sodium-fabric") && ctx.installedMods.none { it.fileName.startsWith("sodium-fabric") }
        }
        val vm = browse(w, game, checker)
        advanceUntilIdle()
        listOf(SODIUM_EXTRA, REESES_OPTIONS).forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }
        vm.openReview()
        advanceUntilIdle()
        assertEquals("Sodium", vm.state.value.review!!.downloads.first().title)

        vm.download()
        advanceUntilIdle()
        assertEquals(3, w.mods.installed(game).size)
        assertTrue(vm.state.value.batch.let { it == null || it.failed.isEmpty() })
    }

    @Test
    fun aSelectedDependencyInstallsBeforeTheModThatNeedsIt() = runTest(dispatcher) {
        val (w, game) = world()
        val checker = w.scanning { jar, ctx ->
            !jar.name.startsWith("sodium-fabric") && ctx.installedMods.none { it.fileName.startsWith("sodium-fabric") }
        }
        val vm = browse(w, game, checker)
        advanceUntilIdle()
        listOf(SODIUM_EXTRA, SODIUM).forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }
        vm.openReview()
        advanceUntilIdle()
        assertEquals("Sodium", vm.state.value.review!!.downloads.first().title)

        vm.download()
        advanceUntilIdle()
        assertEquals(2, w.mods.installed(game).size)
        assertTrue(vm.state.value.batch.let { it == null || it.failed.isEmpty() })
    }

    @Test
    fun aModTheScanRefusesIsReportedWithTheReason() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = browse(w, game, w.scanning { jar, _ -> jar.name.startsWith("sodiumcoreshadersupport") })
        advanceUntilIdle()
        listOf(SODIUM, CORE_SHADER_SUPPORT, VIDEO_SETTINGS_BUTTON).forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }
        val refused = vm.state.value.all.single { it.project.projectId == CORE_SHADER_SUPPORT }.project.title
        vm.openReview()
        advanceUntilIdle()

        vm.download()
        advanceUntilIdle()
        assertEquals(2, w.mods.installed(game).size)
        val batch = vm.state.value.batch!!
        assertTrue(batch.finished)
        assertEquals(listOf(BatchFailure(refused, MISSING_SODIUM)), batch.failed)

        vm.dismissBatch()
        advanceUntilIdle()
        assertEquals(null, vm.state.value.batch)
    }

    @Test
    fun aBatchDuringAnInstallAddsNothingAndSaysWhy() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = browse(w, game)
        advanceUntilIdle()
        listOf(SODIUM, CORE_SHADER_SUPPORT).forEach { id -> vm.toggle(vm.state.value.all.single { it.project.projectId == id }) }
        vm.openReview()
        advanceUntilIdle()
        w.runningInstalls.value = mapOf(game.id to null)

        vm.download()
        advanceUntilIdle()
        assertTrue(w.mods.installed(game).isEmpty())
        val failed = vm.state.value.batch!!.failed
        assertEquals(2, failed.size)
        assertTrue(failed.all { it.busy == false && it.reason == null })
    }

    @Test
    fun sortAndCategoriesGoIntoTheSearch() = runTest(dispatcher) {
        val (w, game) = world()
        val vm = w.browse(game.id, ModSources(listOf(recorded)), type = ProjectType.SHADER)
        advanceUntilIdle()
        vm.setSort(SearchSort.DOWNLOADS)
        vm.toggleCategory("realistic")
        advanceUntilIdle()
        val last = queries.last()
        assertEquals(ProjectType.SHADER, last.type)
        assertEquals(SearchSort.DOWNLOADS, last.sort)
        assertEquals(listOf("realistic"), last.categories)
        assertEquals("1.21.4", last.minecraftVersion)
    }

    @Test
    fun modpackBrowseHasNoInstanceAndUsesItsOwnFilters() = runTest(dispatcher) {
        val (w, _) = world()
        val vm = w.browse(null, ModSources(listOf(recorded)), type = ProjectType.MODPACK)
        advanceUntilIdle()
        assertEquals(null, queries.last().minecraftVersion)
        vm.setGameVersion("1.21.1")
        vm.setLoader(Loader.FABRIC)
        advanceUntilIdle()
        assertEquals("1.21.1", queries.last().minecraftVersion)
        assertEquals(Loader.FABRIC, queries.last().loader)
        assertEquals(vm.state.value.all, vm.state.value.visible)
    }

    private companion object {
        const val SODIUM = "AANobbMI"
        const val SODIUM_EXTRA = "PtjYWJkn"
        const val REESES_OPTIONS = "Bh37bMuy"
        const val CORE_SHADER_SUPPORT = "G8yJPRdl"
        const val VIDEO_SETTINGS_BUTTON = "tu2FohxL"
        val MISSING_SODIUM = CompatReason("missing_dependency", Level.BROKEN, ReasonSource.DEEP_SCAN, "Needs another mod that is not installed.", mapOf("mod" to "sodium"))
    }
}
