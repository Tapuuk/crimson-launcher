package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.instance.CopyParts
import com.phonelauncher.app.instance.InstanceOps
import com.phonelauncher.app.instance.OpsEvent
import com.phonelauncher.app.instance.OpsResult
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

@OptIn(ExperimentalCoroutinesApi::class)
class InstanceOpsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    @Test
    fun copyLeavesOutWhatIsSwitchedOffAndTheOriginalsLogs() = runTest(dispatcher) {
        val w = world()
        val game = w.paths.gameDir(FakeData.FABRIC_ID)
        listOf(
            "saves/World/level.dat", "options.txt", "mods/a.jar", "servers.dat", "logs/latest.log", "screenshots/s.png",
            "backups/2026-01-01_00-00-00_World.zip", "backups/launcher/2026-01-02_00-00-00_World.zip",
        ).forEach {
            game.resolve(it).apply { parentFile!!.mkdirs() }.writeText(it)
        }

        val copy = w.ops.copy(FakeData.FABRIC_ID, " Fabric copy ", CopyParts(worlds = false, gameOptions = false))

        assertNotNull(copy)
        val to = w.paths.gameDir(copy!!.id)
        assertFalse(to.resolve("saves").exists())
        assertFalse(to.resolve("backups").exists())
        assertFalse(to.resolve("options.txt").exists())
        assertFalse(to.resolve("logs").exists())
        assertEquals("mods/a.jar", to.resolve("mods/a.jar").readText())
        assertTrue(to.resolve("servers.dat").isFile)
        assertTrue(to.resolve("screenshots/s.png").isFile)
        val original = w.instances.get(FakeData.FABRIC_ID)!!
        val stored = w.instances.get(copy.id)!!
        assertEquals("Fabric copy", stored.name)
        assertEquals(original.settings, stored.settings)
        assertEquals(original.loaderVersion, stored.loaderVersion)
        assertTrue(game.resolve("saves/World/level.dat").isFile)
    }

    @Test
    fun renameAndDeleteRefuseWhileInstalling() = runTest(dispatcher) {
        val w = world()
        w.runningInstalls.value = mapOf(FakeData.FABRIC_ID to null)

        assertEquals(OpsResult.BUSY, w.ops.rename(FakeData.FABRIC_ID, "New"))
        assertFalse(w.ops.requestDelete(FakeData.FABRIC_ID))
        assertNull(w.ops.copy(FakeData.FABRIC_ID, "Copy", CopyParts()))

        assertEquals("Fabric 1.21.4", w.instances.get(FakeData.FABRIC_ID)!!.name)
        assertTrue(w.ops.pending.value.isEmpty())
    }

    // runCurrent, because advanceUntilIdle leaves the app scope's work (backgroundScope here) alone.
    @Test
    fun deleteWaitsForTheSnackbar() = runTest(dispatcher) {
        val w = world()
        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        assertEquals(listOf(FakeData.FABRIC_ID), w.ops.pending.value.map { it.id })

        w.ops.undoDelete(FakeData.FABRIC_ID)
        w.ops.commitDelete(FakeData.FABRIC_ID)
        runCurrent()
        assertNotNull(w.instances.get(FakeData.FABRIC_ID))
        assertTrue(w.retiredShortcuts.isEmpty())

        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        w.ops.commitDelete(FakeData.FABRIC_ID)
        runCurrent()
        assertNull(w.instances.get(FakeData.FABRIC_ID))
        assertTrue(w.ops.pending.value.isEmpty())
        assertEquals(listOf(FakeData.FABRIC_ID), w.retiredShortcuts)
    }

    @Test
    fun deleteCommitsAtTheEndOfTheUndoWindowWithoutHome() = runTest(dispatcher) {
        val w = world()
        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        val marker = File(w.paths.gameDir(FakeData.FABRIC_ID), ".delete-pending")
        assertTrue(marker.exists())

        advanceTimeBy(InstanceOps.UNDO_WINDOW_MS - 1)
        runCurrent()
        assertNotNull(w.instances.get(FakeData.FABRIC_ID))

        advanceTimeBy(2)
        runCurrent()
        assertNull(w.instances.get(FakeData.FABRIC_ID))
        assertTrue(w.ops.pending.value.isEmpty())
        assertEquals(listOf(FakeData.FABRIC_ID), w.retiredShortcuts)
    }

    @Test
    fun undoKeepsTheInstanceAndClearsTheMarker() = runTest(dispatcher) {
        val w = world()
        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        w.ops.undoDelete(FakeData.FABRIC_ID)
        runCurrent()
        advanceTimeBy(InstanceOps.UNDO_WINDOW_MS * 2)
        runCurrent()
        assertNotNull(w.instances.get(FakeData.FABRIC_ID))
        assertFalse(File(w.paths.gameDir(FakeData.FABRIC_ID), ".delete-pending").exists())

        w.ops.cleanUpAfterKill()
        assertNotNull(w.instances.get(FakeData.FABRIC_ID))
    }

    @Test
    fun startupFinishesADeleteAKillCaughtInTheUndoWindow() = runTest(dispatcher) {
        val w = world()
        val game = w.paths.gameDir(FakeData.FABRIC_ID).apply { mkdirs() }
        game.resolve("options.txt").writeText("x")
        File(game, ".delete-pending").createNewFile()

        w.ops.cleanUpAfterKill()

        assertNull(w.instances.get(FakeData.FABRIC_ID))
        assertFalse(game.exists())
        assertEquals(listOf(FakeData.FABRIC_ID), w.retiredShortcuts)
        assertNotNull(w.instances.get(FakeData.FORGE_OLD_ID))
    }

    private suspend fun FakeWorld.ids() = instances.instances().first().map { it.id }

    private suspend fun FakeWorld.refusesEverything(id: String) {
        val before = ids()
        assertEquals(OpsResult.BUSY, ops.rename(id, "New"))
        assertNull(ops.copy(id, "Copy", CopyParts()))
        assertFalse(ops.requestDelete(id))
        assertFalse(ops.free(id))
        assertEquals("Fabric 1.21.4", instances.get(id)!!.name)
        assertEquals(before, ids())
        assertTrue(ops.pending.value.isEmpty())
    }

    @Test
    fun everythingRefusesWhileTheGameRuns() = runTest(dispatcher) {
        val w = world()
        w.launcher.play(FakeData.FABRIC_ID)
        assertTrue(w.launcher.isRunning(FakeData.FABRIC_ID))
        w.refusesEverything(FakeData.FABRIC_ID)
        w.launcher.cancel()
    }

    @Test
    fun everythingRefusesWhileAContentPageChangesMods() = runTest(dispatcher) {
        val w = world()
        val done = CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { done.await() } }
        runCurrent()
        w.refusesEverything(FakeData.FABRIC_ID)
        done.complete(Unit)
    }

    @Test
    fun contentEditsSaysWhenAnInstanceIsHeldWithoutTakingIt() = runTest(dispatcher) {
        val w = world()
        assertFalse(w.edits.isHeld(FakeData.FABRIC_ID))
        val done = CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { done.await() } }
        runCurrent()
        assertTrue(w.edits.isHeld(FakeData.FABRIC_ID))
        assertTrue(runCatching { w.edits.edit(FakeData.FABRIC_ID) {} }.exceptionOrNull() is InstanceBusyException)
        done.complete(Unit)
        runCurrent()
        assertFalse(w.edits.isHeld(FakeData.FABRIC_ID))
        w.edits.edit(FakeData.FABRIC_ID) {}
    }

    @Test
    fun everythingRefusesWhileAModpackUpdateIsUnfinished() = runTest(dispatcher) {
        val w = world()
        w.paths.instancesDir.resolve(FakeData.FABRIC_ID).apply { mkdirs() }.resolve("modpack-update.json").writeText("{}")
        w.refusesEverything(FakeData.FABRIC_ID)
    }

    // On the real IO dispatcher, so the check halfway through runs on another thread while the copy holds the lock.
    @Test
    fun copyAndDeleteRefuseAGameAModpackInstallIsStillBuilding() = runTest(dispatcher) {
        val w = world()
        val building = w.instances.create("Pack", "1.21.1", Loader.FABRIC, null, "mrpack:pack")
        assertNull(w.ops.copy(building.id, "Copy", CopyParts()))
        assertFalse(w.ops.requestDelete(building.id))
        assertNotNull(w.instances.get(building.id))
    }

    @Test
    fun aRunningCopyHoldsItsSourceAndIsNoInstanceUntilItFinishes() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, Dispatchers.IO)
        val before = w.ids()
        var listedMidCopy: List<String>? = null
        var refusedMidCopy: Throwable? = null
        // Called halfway, after the stage folder is made and before anything is copied into it.
        w.ops.freeSpace = {
            runBlocking {
                listedMidCopy = w.ids()
                refusedMidCopy = runCatching { w.edits.edit(FakeData.FABRIC_ID) {} }.exceptionOrNull()
            }
            Long.MAX_VALUE
        }

        val copy = w.ops.copy(FakeData.FABRIC_ID, "Running copy", CopyParts())

        assertEquals(before, listedMidCopy)
        assertTrue((refusedMidCopy as? InstanceBusyException)?.alreadyEditing == true)
        assertEquals(before + copy!!.id, w.ids())
        w.edits.edit(FakeData.FABRIC_ID) {}
    }

    @Test
    fun playWaitsOutAPendingDeleteAndThenFindsNoInstance() = runTest(dispatcher) {
        val w = world()
        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        w.launcher.play(FakeData.FABRIC_ID)
        runCurrent()
        assertEquals(LaunchStep.WAITING_FOR_CHANGE, (w.launcher.state.value as LaunchState.Working).step)

        w.ops.commitDelete(FakeData.FABRIC_ID)
        runCurrent()
        assertNull(w.instances.get(FakeData.FABRIC_ID))
        assertEquals(FailReason.NO_INSTANCE, (w.launcher.state.value as LaunchState.Failed).reason)
    }

    @Test
    fun startupFinishesADeleteAKillInterrupted() = runTest(dispatcher) {
        val w = world()
        val game = w.paths.gameDir(FakeData.FABRIC_ID).apply { mkdirs() }
        game.resolve("options.txt").writeText("x")
        assertTrue(w.ops.requestDelete(FakeData.FABRIC_ID))
        w.ops.commitDelete(FakeData.FABRIC_ID)
        runCurrent()
        // The fake repository drops the row but leaves the files, as a kill right after the row would.
        assertNull(w.instances.get(FakeData.FABRIC_ID))
        val kept = w.paths.gameDir(FakeData.FORGE_OLD_ID).apply { mkdirs() }
        File(kept, ".deleting").createNewFile()
        val unmarked = w.paths.gameDir("no-row").apply { mkdirs() }
        val stage = w.paths.cacheDir.resolve("instance-copies/left-over").apply { mkdirs() }

        w.ops.cleanUpAfterKill()

        assertFalse(w.paths.instancesDir.resolve(FakeData.FABRIC_ID).exists())
        assertTrue(kept.isDirectory)
        assertFalse(File(kept, ".deleting").exists())
        assertTrue(unmarked.isDirectory)
        assertFalse(stage.exists())
    }

    @Test
    fun copyLeavesOutLinksAndRefusesWhatWouldNotFit() = runTest(dispatcher) {
        val w = world()
        val game = w.paths.gameDir(FakeData.FABRIC_ID)
        game.resolve("mods").mkdirs()
        game.resolve("mods/a.jar").writeText("a")
        val outside = tmp.newFolder("outside").apply { resolve("secret.txt").writeText("s") }
        Files.createSymbolicLink(game.resolve("linked-folder").toPath(), outside.toPath())
        Files.createSymbolicLink(game.resolve("mods/linked.jar").toPath(), outside.resolve("secret.txt").toPath())

        val copy = w.ops.copy(FakeData.FABRIC_ID, "Linked", CopyParts())!!
        val to = w.paths.gameDir(copy.id)
        assertTrue(to.resolve("mods/a.jar").isFile)
        assertFalse(Files.exists(to.resolve("linked-folder").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(to.resolve("mods/linked.jar").toPath(), LinkOption.NOFOLLOW_LINKS))

        val events = mutableListOf<OpsEvent>()
        backgroundScope.launch { w.ops.events.collect { events += it } }
        runCurrent()
        val before = w.ids()
        w.ops.freeSpace = { 0L }
        assertNull(w.ops.copy(FakeData.FABRIC_ID, "Too big", CopyParts()))
        runCurrent()
        assertEquals(listOf<OpsEvent>(OpsEvent.NoSpace), events)
        assertEquals(before, w.ids())
        assertTrue(w.paths.cacheDir.resolve("instance-copies").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun renameUpdatesThePinnedShortcut() = runTest(dispatcher) {
        val w = world()
        assertEquals(OpsResult.DONE, w.ops.rename(FakeData.FABRIC_ID, " Renamed "))
        assertEquals(listOf("Renamed"), w.renamedShortcuts)
    }
}
