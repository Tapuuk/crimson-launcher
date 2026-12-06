package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.logs.LogEvent
import com.phonelauncher.app.ui.logs.LogExport
import com.phonelauncher.app.ui.logs.LogFileViewModel
import com.phonelauncher.app.ui.logs.LogFiles
import com.phonelauncher.app.ui.logs.runs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LogFileDeleteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).also {
        it.accounts.seed(signedIn = true, offlineUnlocked = true)
    }

    private fun log(w: FakeWorld, path: String) =
        File(w.paths.gameDir(FakeData.FABRIC_ID), path).apply { parentFile!!.mkdirs(); writeText("[12:00:00] [Render thread/INFO]: hi") }

    private fun vm(w: FakeWorld, path: String) = LogFileViewModel(
        FakeData.FABRIC_ID, path, w.instances, w.paths, w.launcher, LogExport(w.accounts, tmp.root.resolve("share"), dispatcher), w.uploader, dispatcher,
    )

    /** Holds the launch in its wait for world work, so the game counts as running until [release] completes. */
    private fun TestScope.startGame(w: FakeWorld, release: CompletableDeferred<Unit>) {
        backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { release.await() } }
        runCurrent()
        w.launcher.play(FakeData.FABRIC_ID)
        runCurrent()
        assertTrue(w.launcher.state.value.toString(), w.launcher.state.value.runs(FakeData.FABRIC_ID))
    }

    @Test
    fun latestLogCannotBeDeletedWhileTheGameRuns() = runTest(dispatcher) {
        val w = world()
        val file = log(w, LogFiles.LATEST)
        val release = CompletableDeferred<Unit>()
        startGame(w, release)
        val vm = vm(w, LogFiles.LATEST)
        runCurrent()
        assertFalse(vm.canDelete.value)
        vm.delete()
        runCurrent()
        assertEquals(LogEvent.Failed, vm.events.first())
        assertTrue(file.exists())
        w.launcher.cancel()
        release.complete(Unit)
    }

    @Test
    fun latestLogStaysWhenTheGameStartsWhileTheDeleteDialogIsOpen() = runTest(dispatcher) {
        val w = world()
        val file = log(w, LogFiles.LATEST)
        val vm = vm(w, LogFiles.LATEST)
        runCurrent()
        assertTrue(vm.canDelete.value)
        val release = CompletableDeferred<Unit>()
        startGame(w, release)
        assertFalse(vm.canDelete.value)
        vm.delete()
        runCurrent()
        assertEquals(LogEvent.Failed, vm.events.first())
        assertTrue(file.exists())
        w.launcher.cancel()
        release.complete(Unit)
    }

    @Test
    fun latestLogIsDeletedWhenTheGameIsStopped() = runTest(dispatcher) {
        val w = world()
        val file = log(w, LogFiles.LATEST)
        val vm = vm(w, LogFiles.LATEST)
        runCurrent()
        assertTrue(vm.canDelete.value)
        vm.delete()
        runCurrent()
        assertEquals(LogEvent.Deleted("latest.log"), vm.events.first())
        assertFalse(file.exists())
    }

    @Test
    fun olderLogsCanBeDeletedWhileTheGameRuns() = runTest(dispatcher) {
        val w = world()
        val file = log(w, "logs/2026-11-19-1.log")
        val release = CompletableDeferred<Unit>()
        startGame(w, release)
        val vm = vm(w, "logs/2026-11-19-1.log")
        runCurrent()
        assertTrue(vm.canDelete.value)
        vm.delete()
        runCurrent()
        assertEquals(LogEvent.Deleted("2026-11-19-1.log"), vm.events.first())
        assertFalse(file.exists())
        w.launcher.cancel()
        release.complete(Unit)
    }
}
