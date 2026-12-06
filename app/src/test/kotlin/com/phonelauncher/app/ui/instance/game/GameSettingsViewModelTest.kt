package com.phonelauncher.app.ui.instance.game

import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.domain.toPlayerDefaults
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.PlayerDefaultsSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class GameSettingsViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun gameVm(w: FakeWorld, instanceId: String) =
        GameSettingsViewModel(instanceId, w.instances, w.paths, w.launcher, w.edits, w.profiler, dispatcher, w.settings)

    @Test
    fun setFovWritesOptionsTxtAndProtectsAgainstGlobalDefaultSync() = runTest(dispatcher) {
        val w = world()
        val inst = w.instances.create("FOV", "1.21.10", Loader.FABRIC, "0.16.10").copy(installed = true)
        w.instances.update(inst)
        val vm = gameVm(w, inst.id)
        advanceUntilIdle()

        vm.setFov(95)
        advanceUntilIdle()
        assertEquals(95, GameOptionsFile(w.paths.gameDir(inst.id)).player("1.21.10").fovDegrees)
        assertEquals(95, vm.state.value.player?.fovDegrees)

        // Changing global FOV default afterward must not clobber the instance's own setting.
        w.settings.update { it.copy(launchDefaults = LaunchDefaults(defaultFov = 110)) }
        val defaults = w.settings.settings.first().launchDefaults.toPlayerDefaults()
        PlayerDefaultsSync.apply(File(w.paths.instancesDir, inst.id), w.paths.gameDir(inst.id), "1.21.10", defaults)
        advanceUntilIdle()
        assertEquals(95, GameOptionsFile(w.paths.gameDir(inst.id)).player("1.21.10").fovDegrees)

        // Setting back to 70 explicitly on the instance is also protected from global defaults.
        vm.setFov(70)
        advanceUntilIdle()
        PlayerDefaultsSync.apply(File(w.paths.instancesDir, inst.id), w.paths.gameDir(inst.id), "1.21.10", defaults)
        assertEquals(70, GameOptionsFile(w.paths.gameDir(inst.id)).player("1.21.10").fovDegrees)
    }

    @Test
    fun rapidBackToBackEditsSerializeWithoutDroppingFov() = runTest(dispatcher) {
        val w = world()
        val inst = w.instances.create("Rapid", "1.21.10", Loader.FABRIC, "0.16.10").copy(installed = true)
        w.instances.update(inst)
        val vm = gameVm(w, inst.id)
        advanceUntilIdle()

        val events = mutableListOf<GameSettingsEvent>()
        val collectJob = backgroundScope.launch { vm.events.collect { events += it } }

        vm.applyPreset(GamePreset.BALANCED)
        vm.setFov(85)
        vm.setFov(100)
        advanceUntilIdle()
        collectJob.cancel()

        assertTrue("expected zero Busy events, got $events", events.none { it is GameSettingsEvent.Busy })
        assertEquals(3, events.count { it == GameSettingsEvent.Edited })
        val file = GameOptionsFile(w.paths.gameDir(inst.id))
        assertEquals(100, file.player("1.21.10").fovDegrees)
        assertEquals(8, file.settings("1.21.10")?.renderDistance)
        assertEquals(100, vm.state.value.player?.fovDegrees)
    }

    @Test
    fun playImmediatelyAfterSetFovWaitsForWriteToFinish() = runTest(dispatcher) {
        val w = world()
        val inst = w.instances.create("Race", "1.21.10", Loader.FABRIC, "0.16.10").copy(installed = true)
        w.instances.update(inst)
        val vm = gameVm(w, inst.id)
        advanceUntilIdle()

        vm.setFov(95)
        var waitedForContent = false
        var launchedFov = -1
        val playJob = launch {
            w.edits.holdForGame(inst.id, onWait = { waitedForContent = true }) {
                launchedFov = GameOptionsFile(w.paths.gameDir(inst.id)).player("1.21.10").fovDegrees
            }
        }
        advanceUntilIdle()
        playJob.join()

        assertTrue("Play should wait while FOV write holds the instance lock", waitedForContent)
        assertEquals(95, launchedFov)
    }

    @Test
    fun globalDefaultFovAppearsImmediatelyInGameTab() = runTest(dispatcher) {
        val w = world()
        val inst = w.instances.create("Inherited", "1.21.10", Loader.FABRIC, "0.16.10").copy(installed = true)
        w.instances.update(inst)
        w.paths.gameDir(inst.id).mkdirs()
        File(w.paths.gameDir(inst.id), "options.txt").writeText("fov:0.0\n")

        val vm = gameVm(w, inst.id)
        advanceUntilIdle()
        assertEquals(70, vm.state.value.player?.fovDegrees)

        w.settings.update { it.copy(launchDefaults = LaunchDefaults(defaultFov = 95)) }
        advanceUntilIdle()
        assertEquals(95, vm.state.value.player?.fovDegrees)

        w.settings.update { it.copy(launchDefaults = LaunchDefaults(defaultFov = 105)) }
        advanceUntilIdle()
        assertEquals(105, vm.state.value.player?.fovDegrees)
    }
}
