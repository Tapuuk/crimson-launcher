package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.ui.browse.BrowseUiState
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.app.ui.mod.ModDetailUiState
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.compat.DefaultCompatChecker
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.RendererId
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Searching "sodium", and opening a result, for Fabric 1.21.4 with Modrinth's recorded answers, the bundled rules and the real checker. */
@OptIn(ExperimentalCoroutinesApi::class)
class SodiumSearchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val fixtures = File("../content/src/test/resources/fixtures/modrinth")
    private val json = Json { ignoreUnknownKeys = true }

    private val recorded = object : ModRepository {
        override val source = ModSource.MODRINTH

        private val response by lazy { json.decodeFromString(ModrinthApi.SearchResponse.serializer(), fixtures.resolve("search_sodium_1214.json").readText()) }
        private val newest by lazy {
            json.decodeFromString(ListSerializer(ModrinthApi.Version.serializer()), fixtures.resolve("versions_sodium_1214.json").readText())
                .associateBy { it.projectId }
        }

        override suspend fun search(query: ModSearchQuery): ModSearchPage {
            val hits = response.hits.map { hit ->
                ModrinthRepository.toProject(hit).copy(dependencies = newest[hit.projectId]?.let(ModrinthRepository::dependencies).orEmpty())
            }
            return ModSearchPage(hits, 0, response.totalHits)
        }

        override suspend fun project(projectId: String): ModProject {
            if (projectId == FABRIC_API) {
                return ModProject(
                    ModSource.MODRINTH, FABRIC_API, "fabric-api", "Fabric API", "", null, 0, null, emptyList(),
                    setOf(Loader.FABRIC), listOf("1.21.4"),
                )
            }
            return ModrinthRepository.toProject(response.hits.single { it.projectId == projectId })
        }

        override suspend fun versions(projectId: String, instance: Instance) =
            listOfNotNull(newest[projectId]?.let { ModrinthRepository.toMetadata(it, ProjectType.MOD) })
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private val noHistory = object : CompatHistory {
        override suspend fun record(outcome: ModOutcome) {}
        override suspend fun outcomes(deviceKey: String, modKey: String) = emptyList<ModOutcome>()
    }

    private class Game(val world: FakeWorld, val id: String, val compat: DefaultCompatChecker)

    private suspend fun TestScope.game(renderer: RendererId): Game {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val made = w.instances.create("Sodium", "1.21.4", Loader.FABRIC, "0.16.9", null)
        w.instances.update(made.copy(settings = made.settings.copy(rendererOverride = renderer)))
        val scanner = JarScanner { System.nanoTime() }
        val rules = CompatRules(RulesSource { File("../compat/src/main/assets/compat/rules.json").inputStream() })
        return Game(w, made.id, DefaultCompatChecker(rules, noHistory, JarModIndex(w.paths, scanner, dispatcher), scanner, dispatcher))
    }

    private suspend fun TestScope.detail(renderer: RendererId, projectId: String): ModDetailUiState {
        val g = game(renderer)
        val w = g.world
        val vm = ModDetailViewModel(g.id, projectId, ModSource.MODRINTH, null, w.instances, ModSources(listOf(recorded)), g.compat, noHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        assertFalse(vm.state.value.error)
        return vm.state.value
    }

    private suspend fun TestScope.search(renderer: RendererId): BrowseUiState {
        val g = game(renderer)
        val w = g.world
        val vm = w.browse(g.id, ModSources(listOf(recorded)), checker = g.compat)
        advanceUntilIdle()
        val state = vm.state.value
        assertFalse(state.error)
        assertEquals(20, state.all.size)
        return state
    }

    private fun BrowseUiState.level(projectId: String) = all.single { it.project.projectId == projectId }.verdict.level

    private fun BrowseUiState.needingSodium() =
        all.filter { item -> item.project.dependencies.any { it.kind == DependencyKind.REQUIRED && it.projectId == SODIUM } }

    @Test
    fun onZinkSodiumAndItsAddOnsAreShown() = runTest(dispatcher) {
        val s = search(RendererId.ZINK)
        assertEquals(Level.WORKS, s.level(SODIUM))
        assertEquals(Level.WORKS, s.level(SODIUM_EXTRA))
        assertTrue(s.visible.any { it.project.projectId == SODIUM })
        assertTrue(s.needingSodium().isNotEmpty())
        assertTrue(s.needingSodium().all { it.verdict.reasons.none { r -> r.code.startsWith("dependency_") } })
    }

    @Test
    fun whereSodiumIsRiskyItsAddOnsAreHiddenWithIt() = runTest(dispatcher) {
        val s = search(RendererId.GL4ES)
        assertEquals(Level.RISKY, s.level(SODIUM))
        assertTrue(s.visible.none { it.project.projectId == SODIUM })
        val addOns = s.needingSodium()
        assertEquals(14, addOns.size)
        addOns.forEach { item ->
            assertTrue(item.project.slug, item in s.all && item !in s.visible)
            val reason = item.verdict.reasons.single { it.code == "dependency_risky" }
            assertEquals("Sodium", reason.args["mod"])
        }
        assertEquals(Level.WORKS, s.level(NO_DEPENDENCIES))
    }

    @Test
    fun theDetailScreenAgreesWithTheSearch() = runTest(dispatcher) {
        val risky = detail(RendererId.GL4ES, SODIUM_EXTRA).verdict
        assertEquals(Level.RISKY, risky.level)
        assertEquals("Sodium", risky.reasons.single { it.code == "dependency_risky" }.args["mod"])
        val works = detail(RendererId.ZINK, SODIUM_EXTRA).verdict
        assertEquals(Level.WORKS, works.level)
        assertTrue(works.reasons.none { it.code.startsWith("dependency_") })
    }

    private companion object {
        const val SODIUM = "AANobbMI"
        const val SODIUM_EXTRA = "PtjYWJkn"
        const val FABRIC_API = "P7dR8mSH"
        /** Better Sodium Video Settings Button, whose newest version lists no dependencies. */
        const val NO_DEPENDENCIES = "tu2FohxL"
    }
}
