package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.ModVerdicts
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.InstanceUiState
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
class InstalledVerdictTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun TestScope.detail(w: FakeWorld, projectId: String) =
        ModDetailViewModel(FakeData.FABRIC_ID, projectId, ModSource.MODRINTH, null, w.instances, ModSources(listOf(w.modRepo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)

    @Test
    fun installedModShowsTheVerdictTheModsListShows() = runTest(dispatcher) {
        val w = world()
        val before = detail(w, JEI)
        advanceUntilIdle()
        assertFalse(before.state.value.deepScanned)
        before.install()
        advanceUntilIdle()

        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val listed = w.mods.installed(instance).single { it.metadata?.projectId == JEI }
        assertTrue(listed.verdict!!.reasons.any { it.source == ReasonSource.DEEP_SCAN })

        val after = detail(w, JEI)
        advanceUntilIdle()
        assertEquals(listed.fileName, after.state.value.installedFile)
        assertEquals(listed.verdict, after.state.value.verdict)
        assertTrue(after.state.value.deepScanned)
    }

    @Test
    fun installedModWithoutAVerdictMakesNoClaimAboutAScan() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val meta = w.modRepo.versions(JEI, instance).first()
        w.mods.install(w.mods.fetch(meta), meta, instance)
        val vm = detail(w, JEI)
        advanceUntilIdle()
        assertEquals(CompatVerdict.UNKNOWN, vm.state.value.verdict)
        assertFalse(vm.state.value.deepScanned)
        assertTrue(vm.state.value.installedFile != null)
        assertTrue(vm.state.value.installedUnchecked)
    }

    @Test
    fun requiredModForAnotherLoaderIsNotCounted() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val repo = StubRepo(
            project("KLF", "KotlinLangForge", setOf(Loader.FORGE, Loader.NEOFORGE), instance),
            project("OLD", "Old Lib", setOf(Loader.FABRIC), instance, gameVersions = listOf("1.12.2")),
        )
        val ctx = w.contexts.forInstance(instance)
        val zoomify = ModMetadata(
            source = ModSource.MODRINTH, projectId = "ZOOM", name = "Zoomify",
            loaders = setOf(Loader.FABRIC, Loader.NEOFORGE), gameVersions = listOf(instance.minecraftVersion),
            dependencies = listOf(ModDependency(DependencyKind.REQUIRED, projectId = "KLF")),
        )
        val alone = ModVerdicts(w.compat).of(repo, listOf("Zoomify" to zoomify), ctx).single()
        assertTrue(alone.reasons.toString(), alone.reasons.none { it.code.startsWith("dependency_") })
        assertTrue(alone.level != Level.BROKEN)

        val withOld = zoomify.copy(dependencies = zoomify.dependencies + ModDependency(DependencyKind.REQUIRED, projectId = "OLD"))
        val v = ModVerdicts(w.compat).of(repo, listOf("Zoomify" to withOld), ctx).single()
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("Old Lib"), v.reasons.filter { it.code.startsWith("dependency_") }.map { it.args["mod"] })
    }

    @Test
    fun listVerdictsNeverLookUpRequiredMods() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val asked = mutableListOf<String>()
        val repo = object : ModRepository by StubRepo() {
            override suspend fun project(projectId: String): ModProject = asked.add(projectId).let { error("no network in a list") }
        }
        val zoomify = ModMetadata(
            source = ModSource.MODRINTH, projectId = "ZOOM", name = "Zoomify",
            loaders = setOf(Loader.FABRIC), gameVersions = listOf(instance.minecraftVersion),
            dependencies = listOf(ModDependency(DependencyKind.REQUIRED, projectId = "OLD")),
        )
        val v = ModVerdicts(w.compat).of(repo, listOf("Zoomify" to zoomify), w.contexts.forInstance(instance), fetchMissing = false).single()
        assertEquals(emptyList<String>(), asked)
        assertTrue(v.reasons.none { it.code.startsWith("dependency_") })
    }

    @Test
    fun turnedOffModsCountOnlyAsOff() {
        fun mod(name: String, level: Level, enabled: Boolean = true) = InstalledMod(
            name, enabled, name, 1, verdict = CompatVerdict(level, listOf(CompatReason("x", level, ReasonSource.RULES_DB, "x")), emptyList()),
        )
        val s = InstanceUiState(mods = listOf(mod("a", Level.WORKS), mod("iris", Level.RISKY, enabled = false), mod("b", Level.UNKNOWN)))
        assertEquals(1, s.count(Level.WORKS))
        assertEquals(0, s.count(Level.RISKY))
        assertEquals(1, s.count(Level.UNKNOWN))
        assertEquals(1, s.off)
    }

    private fun project(id: String, title: String, loaders: Set<Loader>, instance: Instance, gameVersions: List<String> = listOf(instance.minecraftVersion)) =
        ModProject(ModSource.MODRINTH, id, id.lowercase(), title, "", null, 0, null, emptyList(), loaders, gameVersions)

    private class StubRepo(vararg projects: ModProject) : ModRepository {
        private val byId = projects.associateBy { it.projectId }
        override val source = ModSource.MODRINTH
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
        override suspend fun project(projectId: String) = byId[projectId] ?: error("no $projectId")
        override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private companion object {
        const val JEI = "JIEMhMuU"
    }
}
