package com.phonelauncher.app

import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.ui.instance.worlds.WorldsEvent
import com.phonelauncher.app.ui.instance.worlds.WorldsViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.OutputStream
import java.util.Optional
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WorldsWhileBusyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).also { it.accounts.seed(signedIn = true, offlineUnlocked = true) }

    private class SlowFiles(val release: CompletableDeferred<Unit>) : LocalFiles {
        override fun displayName(uri: String) = "x.zip"
        override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File = error("not used")
        override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) {
            release.await()
            write(OutputStream.nullOutputStream())
        }
    }

    private fun TestScope.worlds(w: FakeWorld, files: LocalFiles): WorldsViewModel {
        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, GameFilesChanges(RuntimeEnvironment.getApplication()), Optional.empty(), Provider { error("not used") },
            PlayTimeCredits(w.instances, w.sessions), Provider { w.ops }, backgroundScope, dispatcher,
        ).apply { start() }
        return WorldsViewModel(
            FakeData.FABRIC_ID, w.instances, w.paths, files, w.launcher, w.edits, tmp.root.resolve("share"), startup, dispatcher,
            DataPackTargets(w.paths, w.modIndex, dispatcher),
        )
    }

    private fun saves(w: FakeWorld) = File(w.paths.gameDir(FakeData.FABRIC_ID), "saves")

    private fun saveWorld(w: FakeWorld, folder: String) = File(saves(w), folder).apply { mkdirs(); File(this, "level.dat").writeText("x") }

    @Test
    fun deletingAWorldWhileItsBackupIsSavedSaysToWaitAndKeepsIt() = runTest(dispatcher) {
        val w = world()
        saveWorld(w, "Island")
        val release = CompletableDeferred<Unit>()
        val vm = worlds(w, SlowFiles(release))
        runCurrent()
        val island = vm.state.value.worlds.single()

        vm.saveBackup(island.folder, "content://picked")
        runCurrent()
        assertTrue(vm.state.value.busy)
        vm.delete(island)
        assertEquals(WorldsEvent.Busy(gameRunning = false), vm.events.first())
        assertTrue(File(saves(w), "Island").isDirectory)

        release.complete(Unit)
        assertEquals(WorldsEvent.Saved("Island"), vm.events.first())
        vm.delete(island)
        assertEquals(WorldsEvent.Deleted("Island"), vm.events.first())
    }

    @Test
    fun joiningAWorldDeletedOutsideTheLauncherDropsItFromTheList() = runTest(dispatcher) {
        val w = world()
        saveWorld(w, "Creative test")
        saveWorld(w, "Island")
        val vm = worlds(w, SlowFiles(CompletableDeferred()))
        runCurrent()
        val gone = vm.state.value.worlds.first { it.folder == "Creative test" }
        File(saves(w), "Creative test").deleteRecursively()

        vm.join(gone)
        runCurrent()
        assertEquals(listOf("Island"), vm.state.value.worlds.map { it.folder })
        w.launcher.cancel()
    }
}
