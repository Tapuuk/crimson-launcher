package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ModDetailTests {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world(): Pair<FakeWorld, Instance> {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        return w to w.instances.create("Packs", "1.21.4", Loader.FABRIC, "0.16.9", null)
    }

    private fun packProject(id: String) = ModProject(
        ModSource.MODRINTH, id, id, id, "", null, 0, null, emptyList(), emptySet(), listOf("1.21.4"),
    )

    private fun packMeta(id: String, type: ProjectType) = ModMetadata(
        ModSource.MODRINTH, projectId = id, versionId = "v-$id", name = id, fileName = "$id.zip",
        downloadUrl = "https://cdn.modrinth.com/data/$id/$id.zip", sha1 = id.padEnd(40, '0'), projectType = type,
    )

    private fun packRepo(id: String, type: ProjectType) = object : ModRepository {
        override val source = ModSource.MODRINTH
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(listOf(packProject(id)), 0, 1)
        override suspend fun project(projectId: String) = packProject(id)
        override suspend fun versions(projectId: String, instance: Instance) = listOf(packMeta(id, type))
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private fun writeZip(file: File, packFormat: Int = 46) {
        file.parentFile?.mkdirs()
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("pack.mcmeta"))
            z.write("""{"pack":{"pack_format":$packFormat}}""".toByteArray())
            z.closeEntry()
        }
    }

    @Test
    fun resourcePackInstalledFromDetailIsEnabledInOptions() = runTest(dispatcher) {
        val (w, game) = world()
        val gameDir = w.paths.gameDir(game.id)
        File(gameDir, "options.txt").apply { parentFile.mkdirs() }.writeText("resourcePacks:[\"vanilla\",\"file/a.zip\"]\n")
        val installer = object : ModInstaller by w.mods {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod =
                w.mods.install(cached, meta, instance, verdict, enabled).also { m ->
                    writeZip(File(gameDir, "resourcepacks/${m.fileName}"))
                }
        }
        val vm = ModDetailViewModel(
            game.id, "fresh", ModSource.MODRINTH, ProjectType.RESOURCEPACK,
            w.instances, ModSources(listOf(packRepo("fresh", ProjectType.RESOURCEPACK))),
            w.compat, w.compatHistory, w.contexts, installer, w.modIndex, w.edits, dispatcher, paths = w.paths,
        )
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        assertEquals("fresh.zip", vm.state.value.installedFile)
        assertTrue(File(gameDir, "options.txt").readText().contains("\"file/fresh.zip\""))
    }

    @Test
    fun detailShowsAndRemovesInstalledResourcePackAndShader() = runTest(dispatcher) {
        for (type in listOf(ProjectType.RESOURCEPACK, ProjectType.SHADER)) {
            val (w, game) = world()
            val id = if (type == ProjectType.RESOURCEPACK) "faithful" else "bsl"
            val folder = if (type == ProjectType.RESOURCEPACK) "resourcepacks" else "shaderpacks"
            val installedMeta = packMeta(id, type)
            val file = File(w.paths.gameDir(game.id), "$folder/${installedMeta.fileName}")
            writeZip(file)
            val installer = object : ModInstaller by w.mods {
                override suspend fun packs(instance: Instance, type: ProjectType) =
                    if (file.exists() && type == installedMeta.projectType) listOf(installedMeta) else emptyList()
            }
            val vm = ModDetailViewModel(
                game.id, id, ModSource.MODRINTH, type,
                w.instances, ModSources(listOf(packRepo(id, type))),
                w.compat, w.compatHistory, w.contexts, installer, w.modIndex, w.edits, dispatcher, paths = w.paths,
            )
            advanceUntilIdle()

            assertEquals("${id}.zip", vm.state.value.installedFile)

            vm.remove()
            advanceUntilIdle()

            assertNull(vm.state.value.installedFile)
            assertFalse(file.exists())
        }
    }

    @Test
    fun cancelClearsBlockedStateAfterBrokenDeepScan() = runTest(dispatcher) {
        val (w, game) = world()
        val broken = CompatVerdict(Level.BROKEN, listOf(CompatReason("bad", Level.BROKEN, ReasonSource.DEEP_SCAN, "Broken")), emptyList())
        val checker = object : CompatChecker by w.compat {
            override suspend fun deep(jar: File, ctx: CompatContext) = broken
            override suspend fun deep(jar: File, ctx: CompatContext, meta: ModMetadata?) = broken
        }
        val vm = ModDetailViewModel(
            game.id, "sodium", ModSource.MODRINTH, ProjectType.MOD,
            w.instances, ModSources(listOf(packRepo("sodium", ProjectType.MOD))),
            checker, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher, paths = w.paths,
        )
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()
        assertTrue(vm.state.value.blocked)

        vm.cancel()
        assertFalse(vm.state.value.blocked)
        assertNull(vm.state.value.step)
    }

    private fun cullingVersion(v: String) = ModMetadata(
        ModSource.MODRINTH, projectId = "culling", versionId = "v$v", name = "Entity Culling $v", version = v,
        fileName = "entityculling-$v.jar", downloadUrl = "https://cdn.modrinth.com/data/culling/$v.jar", sha1 = v.padEnd(40, '0'),
        projectType = ProjectType.MOD,
    )

    @Test
    fun theInstalledVersionIsSelectedAndAnotherOneSwitchesTheFile() = runTest(dispatcher) {
        val (w, game) = world()
        val newest = cullingVersion("1.12.2")
        val older = cullingVersion("1.12.0")
        val repo = object : ModRepository {
            override val source = ModSource.MODRINTH
            override suspend fun search(query: ModSearchQuery) = ModSearchPage(listOf(packProject("culling")), 0, 1)
            override suspend fun project(projectId: String) = packProject("culling")
            override suspend fun versions(projectId: String, instance: Instance) = listOf(newest, older)
            override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
        }
        fun detail() = ModDetailViewModel(
            game.id, "culling", ModSource.MODRINTH, ProjectType.MOD, w.instances, ModSources(listOf(repo)),
            w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher, paths = w.paths,
        )
        w.mods.install(w.mods.fetch(older), older, game)

        val vm = detail()
        advanceUntilIdle()
        assertEquals("v1.12.0", vm.state.value.selectedVersionId)
        assertEquals("v1.12.0", vm.state.value.installedVersionId)
        assertFalse(vm.state.value.switching)

        vm.selectVersion("v1.12.2")
        advanceUntilIdle()
        assertTrue(vm.state.value.switching)

        vm.install()
        advanceUntilIdle()
        assertEquals(listOf("entityculling-1.12.2.jar"), w.mods.installed(game).map { it.fileName })
        assertEquals("entityculling-1.12.2.jar", vm.state.value.installedFile)
        assertEquals("v1.12.2", vm.state.value.installedVersionId)
        assertFalse(vm.state.value.switching)
    }
}
