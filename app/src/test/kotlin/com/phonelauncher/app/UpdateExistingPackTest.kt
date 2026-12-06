package com.phonelauncher.app

import android.content.Context
import android.os.storage.StorageManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.app.ui.modpack.ModpackActions
import com.phonelauncher.app.ui.modpack.ModpackImportScreen
import com.phonelauncher.app.ui.modpack.ModpackUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import com.phonelauncher.app.ui.modpack.ChoiceProblem
import com.phonelauncher.app.work.ModpackUpdateWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import androidx.work.testing.WorkManagerTestInitHelper
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.ui.modpack.ModpackImportViewModel
import com.phonelauncher.app.ui.modpack.PackMatch
import com.phonelauncher.app.ui.modpack.PackStage
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.util.Optional
import java.util.UUID

/** Installing a pack whose project is already installed asks whether to update that instance, like Prism. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [UpdateExistingPackTest.RoomyStorage::class])
class UpdateExistingPackTest {
    /** Robolectric's StorageManager has no volumes, so InstallWork's space check would fail before any work starts. */
    @Implements(StorageManager::class)
    class RoomyStorage {
        @Implementation fun getUuidForPath(path: File): UUID = StorageManager.UUID_DEFAULT
        @Implementation fun getAllocatableBytes(uuid: UUID): Long = 1L shl 40
        @Implementation fun allocateBytes(uuid: UUID, bytes: Long) = Unit
    }

    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val compose = createComposeRule()
    private val dispatcher = StandardTestDispatcher()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world(): FakeWorld {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        return w
    }

    /** The fake importer names a pack's project after its file: "Big Pack.mrpack" is project big-pack. */
    private fun TestScope.open(w: FakeWorld, name: String = "Big Pack", expect: PackStage = PackStage.Choosing): Pair<ModpackImportViewModel, File> {
        val incoming = File(w.paths.cacheDir, "incoming/$name/$name.mrpack").apply { parentFile!!.mkdirs(); writeText(name) }
        val vm = ModpackImportViewModel(
            w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, NoDownloads,
            w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher, Optional.empty(), SavedStateHandle(mapOf("incomingFile" to incoming.path)),
        )
        advanceUntilIdle()
        assertEquals(expect, vm.state.value.stage)
        return vm to incoming
    }

    private suspend fun FakeWorld.packInstance(
        name: String, project: String?, version: String = "1.0", installed: Boolean = true, mc: String = "1.20.1",
    ): Instance {
        val made = instances.create(name, mc, Loader.FABRIC, "0.16.10", "modrinth:$name@$version")
        val instance = made.copy(installed = installed).also { instances.update(it) }
        project?.let { managedPacks.save(instance.id, ManagedPack(ModSource.MODRINTH, name, version, it, "v$version")) }
        return instance
    }

    private fun packFiles(w: FakeWorld) = File(w.paths.cacheDir, "import").walk().filter { it.isFile }.map { it.readText() }.toList()

    private fun installsStarted() = WorkManager.getInstance(context).getWorkInfosForUniqueWork(InstallWork.MODPACK_NAME).get().size

    private fun updates(id: String) = WorkManager.getInstance(context).getWorkInfosForUniqueWork(InstallWork.updateName(id)).get()

    @Test
    fun everyInstalledInstanceOfTheSameProjectIsOfferedBeforeTheReview() = runTest(dispatcher) {
        val w = world()
        val survival = w.packInstance("Big Pack", "big-pack", "2.3.0")
        val hardcore = w.packInstance("Big Pack hardcore", "big-pack", "2.1.0", mc = "1.19.2")
        w.packInstance("Big Pack still installing", "big-pack", installed = false)
        w.packInstance("Other Pack", "other-pack")
        w.packInstance("Unmanaged", null)

        val (vm, _) = open(w)
        assertEquals(
            listOf(PackMatch(survival.id, "Big Pack", "2.3.0", "1.20.1", Loader.FABRIC), PackMatch(hardcore.id, "Big Pack hardcore", "2.1.0", "1.19.2", Loader.FABRIC)),
            vm.state.value.matches,
        )
        vm.install()
        advanceUntilIdle()
        assertEquals("the review's Install can't run under the choice", 0, installsStarted())
    }

    @Test
    fun installAsNewGoesOnToTheReviewAndInstallsANewInstance() = runTest(dispatcher) {
        val w = world()
        w.packInstance("Big Pack", "big-pack")
        val (vm, _) = open(w)
        vm.reviewNew()
        assertEquals(PackStage.Review, vm.state.value.stage)
        assertEquals(0, installsStarted())
        vm.install()
        advanceUntilIdle()
        assertEquals(1, installsStarted())
    }

    @Test
    fun updateGoesThroughTheModpackPageUpdateWithThisPackFile() = runTest(dispatcher) {
        val w = world()
        val target = w.packInstance("Big Pack", "big-pack")
        val (vm, _) = open(w)
        vm.updateExisting(target.id)
        assertEquals(PackStage.StartingUpdate(target.id), vm.state.value.stage)
        vm.updateExisting(target.id)
        vm.reviewNew()
        vm.cancel()
        assertEquals("taps while the file moves are ignored", PackStage.StartingUpdate(target.id), vm.state.value.stage)
        advanceUntilIdle()

        assertEquals(PackStage.Updating(target.id), vm.state.value.stage)
        assertEquals(1, updates(target.id).size)
        val moved = File(w.paths.cacheDir, "work/modpack-update/${target.id}").walk().filter { it.isFile }.map { it.readText() }.toList()
        assertEquals(listOf("Big Pack"), moved)
        assertTrue("the import screen's copy is gone", packFiles(w).isEmpty())
        assertEquals(0, installsStarted())
    }

    @Test
    fun aRunningGameKeepsThePackAndInstallAsNewStillWorks() = runTest(dispatcher) {
        val w = world()
        val target = w.packInstance("Big Pack", "big-pack")
        val (vm, _) = open(w)
        w.gameProcessAlive = true
        vm.updateExisting(target.id)
        advanceUntilIdle()

        assertEquals(PackStage.Choosing, vm.state.value.stage)
        assertEquals(ChoiceProblem.Message(context.getString(R.string.modpack_update_game_running)), vm.state.value.choiceProblem)
        assertTrue(updates(target.id).isEmpty())
        assertEquals("the pack is kept", listOf("Big Pack"), packFiles(w))

        vm.reviewNew()
        assertEquals(null, vm.state.value.choiceProblem)
        vm.install()
        advanceUntilIdle()
        assertEquals(1, installsStarted())
    }

    @Test
    fun anUpdateAlreadyQueuedForTheInstanceSaysSoAndKeepsThePack() = runTest(dispatcher) {
        val w = world()
        val target = w.packInstance("Big Pack", "big-pack")
        val queued = OneTimeWorkRequestBuilder<ModpackUpdateWorker>().setInitialDelay(1, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(InstallWork.updateName(target.id), ExistingWorkPolicy.KEEP, queued).result.get()
        val (vm, _) = open(w)
        vm.updateExisting(target.id)
        advanceUntilIdle()

        assertEquals(PackStage.Choosing, vm.state.value.stage)
        assertEquals(ChoiceProblem.AlreadyUpdating("Big Pack"), vm.state.value.choiceProblem)
        assertEquals(listOf(queued.id), updates(target.id).map { it.id })
        assertEquals(listOf("Big Pack"), packFiles(w))
    }

    @Test
    fun anInstanceThatWasNotOfferedIsNotUpdated() = runTest(dispatcher) {
        val w = world()
        w.packInstance("Big Pack", "big-pack")
        val other = w.packInstance("Other Pack", "other-pack")
        val (vm, _) = open(w)
        vm.updateExisting(other.id)
        advanceUntilIdle()
        assertEquals(PackStage.Choosing, vm.state.value.stage)
        assertTrue(updates(other.id).isEmpty())
    }

    @Test
    fun aPackNobodyHasInstalledGoesStraightToTheReview() = runTest(dispatcher) {
        val w = world()
        w.packInstance("Other Pack", "other-pack")
        w.packInstance("Big Pack", "big-pack", installed = false)
        val (vm, _) = open(w, expect = PackStage.Review)
        assertEquals(emptyList<PackMatch>(), vm.state.value.matches)
        vm.install()
        advanceUntilIdle()
        assertEquals(1, installsStarted())
    }

    @Test
    fun theSettingTurnsTheSuggestionOff() = runTest(dispatcher) {
        val w = world()
        w.packInstance("Big Pack", "big-pack")
        w.settings.update { it.copy(suggestPackUpdate = false) }
        val (vm, _) = open(w, expect = PackStage.Review)
        assertEquals(emptyList<PackMatch>(), vm.state.value.matches)
    }

    @Test
    fun theDialogSaysWhatEachUpdateChanges() {
        val picked = mutableListOf<String>()
        val plan = FakeModpackImporter.samplePlan("Big Pack")
        val state = ModpackUiState(
            stage = PackStage.Choosing, plan = plan,
            matches = listOf(
                PackMatch("a", "Big Pack", "2.3.0", "1.20.1", Loader.FABRIC),
                PackMatch("b", "Big Pack newer", "2.10.0", "1.20.1", Loader.FABRIC),
                PackMatch("c", "Big Pack same", "2.4.0", "1.21.1", Loader.FABRIC),
                PackMatch("d", "Big Pack forge", "2.2.0", "1.19.2", Loader.FORGE),
            ),
            choiceProblem = ChoiceProblem.AlreadyUpdating("Big Pack"),
        )
        val actions = ModpackActions({}, {}, {}, {}, {}, {}, {}, {}, {}, onUpdateExisting = { picked += it }, onReviewNew = { picked += "new" })
        compose.setContent { LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) { ModpackImportScreen(state, actions) } }

        compose.onNodeWithText("Update an existing instance?").assertExists()
        compose.onNodeWithText("Big Pack is already updating. Try again when it's done.").assertExists()
        compose.onNodeWithText("2.3.0 to 2.4.0").assertExists()
        compose.onNodeWithText("Downgrade: 2.10.0 to 2.4.0").assertExists()
        compose.onNodeWithText("Reinstall 2.4.0").assertExists()
        compose.onNodeWithText("Minecraft 1.21.1 to 1.20.1: back up worlds first").assertExists()
        compose.onNodeWithText(context.getString(R.string.version_confirm_downgrade)).assertExists()
        compose.onNodeWithText("2.2.0 to 2.4.0").assertExists()
        compose.onNodeWithText("Minecraft 1.19.2 to 1.20.1: back up worlds first").assertExists()
        compose.onNodeWithText("Forge to Fabric: back up worlds first").assertExists()
        compose.onNodeWithText("Update Big Pack").performClick()
        compose.onNodeWithText("Update Big Pack forge").performScrollTo().performClick()
        compose.onNodeWithText("Install as new instance").performClick()
        assertEquals(listOf("a", "d", "new"), picked)
    }
}
