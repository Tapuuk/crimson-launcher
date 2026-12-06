package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.CloseRunningGame
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.ui.instance.worlds.WorldsEvent
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.ui.instance.worlds.WorldsViewModel
import com.phonelauncher.content.worlds.WorldInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Optional
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LockFollowupsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).also {
        it.accounts.seed(signedIn = true, offlineUnlocked = true)
    }

    @Test
    fun playSaysWhatItWaitsForAndCanBeCancelled() = runTest(dispatcher) {
        val w = world()
        val release = CompletableDeferred<Unit>()
        val work = backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID, EditKind.WORLDS) { release.await() } }
        runCurrent()
        w.launcher.play(FakeData.FABRIC_ID)
        runCurrent()
        val waiting = w.launcher.state.value as LaunchState.Working
        assertEquals(LaunchStep.WAITING_FOR_CHANGE, waiting.step)
        assertEquals(EditKind.WORLDS, waiting.waitingFor)
        w.launcher.cancel()
        release.complete(Unit)
        work.join()
        advanceTimeBy(5_000)
        assertTrue(w.engine.launches.isEmpty())
        assertEquals(LaunchState.Idle, w.launcher.state.value)
        assertEquals(1, w.edits.edit(FakeData.FABRIC_ID) { 1 })
    }

    @Test
    fun aGameFromBeforeARestartOnlyLocksItsOwnInstanceAndPlayAsksBeforeClosingIt() = runTest(dispatcher) {
        val w = world()
        File(w.paths.root, "running-game").writeText(FakeData.FABRIC_ID)
        w.gameProcessAlive = true
        assertTrue(w.launcher.isRunning(FakeData.FABRIC_ID))
        assertFalse(w.launcher.isRunning(FakeData.FORGE_OLD_ID))
        assertEquals(1, w.edits.edit(FakeData.FORGE_OLD_ID) { 1 })

        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        val running = w.instances.get(FakeData.FABRIC_ID)!!.name
        assertEquals(CloseRunningGame(FakeData.FORGE_OLD_ID, running), w.launcher.closeAsk.value)
        assertTrue(w.engine.launches.isEmpty())
        w.launcher.keepRunningGame()
        assertNull(w.launcher.closeAsk.value)

        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        w.launcher.closeRunningGame()
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.Failed) advanceTimeBy(10)
        assertEquals(1, w.engine.launches.size)
        assertEquals(FakeData.FORGE_OLD_ID, File(w.paths.root, "running-game").readText())
        w.launcher.cancel()
        runCurrent()
        assertFalse(File(w.paths.root, "running-game").exists())
    }

    @Test
    fun playOnAnotherInstanceWhileAGameRunsHereAsksFirst() = runTest(dispatcher) {
        val w = world()
        w.timing.scale = 1.0
        w.launcher.play(FakeData.FABRIC_ID)
        while (w.engine.launches.isEmpty()) advanceTimeBy(10)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(FakeData.FORGE_OLD_ID, w.launcher.closeAsk.value?.instanceId)
        assertEquals(1, w.engine.launches.size)
        w.launcher.closeRunningGame()
        while (w.engine.launches.size < 2 && w.launcher.state.value !is LaunchState.Failed) advanceTimeBy(10)
        assertEquals(2, w.engine.launches.size)
        assertTrue(w.launcher.isRunning(FakeData.FORGE_OLD_ID))
        assertFalse(w.launcher.isRunning(FakeData.FABRIC_ID))
        w.launcher.cancel()
    }

    @Test
    fun theGameProcessIsCheckedOffTheMainThread() = runTest(dispatcher) {
        val io = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }.asCoroutineDispatcher()
        try {
            val w = FakeWorld(tmp.root, backgroundScope, io)
            assertEquals(1, w.edits.edit(FakeData.FABRIC_ID) { 1 })
            assertTrue(w.gameProcessThreads.isNotEmpty())
            assertTrue(w.gameProcessThreads.toString(), w.gameProcessThreads.all { it == "fake-io" })
        } finally {
            io.close()
        }
    }

    private class Files(private val onWrite: suspend () -> Unit = {}) : LocalFiles {
        val written = ByteArrayOutputStream()
        var copies = 0
        var source: File? = null

        override fun displayName(uri: String) = "Imported.zip"

        override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File {
            copies++
            dir.mkdirs()
            return source!!.copyTo(File(dir, "Imported.zip"), overwrite = true)
        }

        override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) {
            onWrite()
            write(written)
        }
    }

    private fun startup(w: FakeWorld, scope: kotlinx.coroutines.CoroutineScope) = Startup(
        w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
        w.instances, GameFilesChanges(RuntimeEnvironment.getApplication()), Optional.empty(), Provider { error("not used") },
        PlayTimeCredits(w.instances, w.sessions), Provider { w.ops }, scope, dispatcher,
    )

    private fun worlds(w: FakeWorld, files: LocalFiles, startup: Startup) = WorldsViewModel(
        FakeData.FABRIC_ID, w.instances, w.paths, files, w.launcher, w.edits, tmp.root.resolve("share"), startup, dispatcher,
        DataPackTargets(w.paths, w.modIndex, dispatcher),
    )

    private fun saveWorld(w: FakeWorld, folder: String): WorldInfo {
        File(w.paths.gameDir(FakeData.FABRIC_ID), "saves/$folder").apply { mkdirs(); File(this, "level.dat").writeText("x") }
        return WorldInfo(folder, folder, null, false, null, null, null, 0, null)
    }

    @Test
    fun savingAWorldCopiesItOutWithTheInstanceUnlocked() = runTest(dispatcher) {
        val w = world()
        val startup = startup(w, backgroundScope).apply { start() }
        var lockedDuringCopy: Boolean? = null
        val files = Files { lockedDuringCopy = runCatching { w.edits.edit(FakeData.FABRIC_ID) { } }.isFailure }
        val vm = worlds(w, files, startup)
        val world = saveWorld(w, "W")
        runCurrent()
        vm.saveBackup(world.folder, "content://picked")
        assertEquals(WorldsEvent.Saved("W"), vm.events.first())
        assertFalse(vm.state.value.busy)
        assertEquals(false, lockedDuringCopy)
        assertTrue(files.written.size() > 0)

        vm.share(world)
        val shared = (vm.events.first() as WorldsEvent.ShareReady).file
        assertEquals(tmp.root.resolve("share/W.zip"), shared)
        assertTrue(shared.length() > 0)
        assertTrue(w.paths.cacheDir.resolve("world-export").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun importWaitsForStartupsSweepAndTakesTheLock() = runTest(dispatcher) {
        val w = world()
        val startup = startup(w, backgroundScope)
        val files = Files().apply {
            source = tmp.newFile("in.zip").apply {
                ZipOutputStream(outputStream()).use { it.putNextEntry(ZipEntry("Imported/level.dat")); it.write(byteArrayOf(1)) }
            }
        }
        val vm = worlds(w, files, startup)
        runCurrent()
        vm.import("content://zip")
        runCurrent()
        assertEquals(0, files.copies)

        val release = CompletableDeferred<Unit>()
        val holder = backgroundScope.launch { w.edits.install(FakeData.FABRIC_ID) { release.await() } }
        startup.start()
        assertEquals(WorldsEvent.Busy(gameRunning = false), vm.events.first())
        assertFalse(File(w.paths.gameDir(FakeData.FABRIC_ID), "saves/Imported").exists())
        release.complete(Unit)
        holder.join()

        vm.import("content://zip")
        assertTrue(vm.events.first() is WorldsEvent.Imported)
        assertTrue(File(w.paths.gameDir(FakeData.FABRIC_ID), "saves/Imported/level.dat").isFile)
    }

    @Test
    fun resetIconWaitsForTheLock() = runTest(dispatcher) {
        val w = world()
        val startup = startup(w, backgroundScope).apply { start() }
        val vm = worlds(w, Files(), startup)
        val world = saveWorld(w, "W")
        val icon = File(w.paths.gameDir(FakeData.FABRIC_ID), "saves/W/icon.png").apply { writeBytes(byteArrayOf(1)) }
        repeat(50) { advanceTimeBy(100) }

        val release = CompletableDeferred<Unit>()
        val holder = backgroundScope.launch { w.edits.install(FakeData.FABRIC_ID) { release.await() } }
        runCurrent()
        vm.resetIcon(world)
        assertEquals(WorldsEvent.Busy(gameRunning = false), vm.events.first())
        assertTrue(icon.isFile)
        runCurrent()
        release.complete(Unit)
        holder.join()

        vm.resetIcon(world)
        assertEquals(WorldsEvent.IconReset("W"), vm.events.first())
        assertFalse(icon.exists())
    }

    @Test
    fun aWorldsDataPacksRowOpensThePageOnThatWorld() = runTest(dispatcher) {
        val w = world()
        val startup = startup(w, backgroundScope).apply { start() }
        val targets = DataPackTargets(w.paths, w.modIndex, dispatcher)
        val vm = WorldsViewModel(FakeData.FABRIC_ID, w.instances, w.paths, Files(), w.launcher, w.edits, tmp.root.resolve("share"), startup, dispatcher, targets)
        saveWorld(w, "A")
        val b = saveWorld(w, "B")
        vm.pickDataPacks(b)
        val all = listOf(DataPackTarget.World("A", "A"), DataPackTarget.World("B", "B"))
        assertEquals(DataPackTarget.World("B", "B"), targets.preferred(FakeData.FABRIC_ID, all))
    }
}
