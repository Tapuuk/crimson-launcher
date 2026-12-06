package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.crash.CrashViewModel
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CrashFixNamesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun fixesNameModsByProjectTitle() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val extra = ModMetadata(
            source = ModSource.MODRINTH, projectId = "PtjYWJkn", name = "[Fabric] Sodium Extra 0.6.1 for Minecraft 1.21.4",
            fileName = "sodium-extra-0.6.1.jar", sha1 = FakeData.sha1Of("extra"),
        )
        w.mods.install(File(tmp.root, "sodium-extra-0.6.1.jar").apply { writeText("jar") }, extra, instance)
        w.jarNames = mapOf("sodium-extra-0.6.1.jar" to "Sodium Extra")
        val install = Fix.InstallMod(projectId = "sodium", name = "sodium")
        val unknown = Fix.InstallMod(projectId = "nosuchmod", name = "nosuchmod")
        val doctor = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File) =
                Diagnosis("missing_dep", "missing_dep", "", "", null, listOf(install, unknown, Fix.DisableMods(listOf("sodium-extra-0.6.1.jar"))), emptyList(), "")
        }
        val repo = object : ModRepository {
            override val source = ModSource.MODRINTH
            override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
            override suspend fun project(projectId: String) =
                if (projectId == "sodium") ModProject(ModSource.MODRINTH, "AANobbMI", "sodium", "Sodium", "", null, 0, null, emptyList(), emptySet(), emptyList())
                else error("404")
            override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
            override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
        }

        val vm = CrashViewModel(FakeData.FABRIC_ID, tmp.root.path, doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(repo)), w.edits, w.uploader)
        advanceUntilIdle()

        assertEquals("Sodium", vm.state.value.installName(install))
        assertEquals("nosuchmod", vm.state.value.installName(unknown))
        assertEquals("Sodium Extra", vm.state.value.modNames["sodium-extra-0.6.1.jar"])
    }
}
