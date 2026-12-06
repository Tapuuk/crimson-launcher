package com.phonelauncher.app

import com.phonelauncher.app.domain.NewInstanceDefaultsApplier
import com.phonelauncher.app.domain.toPlayerDefaults
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.PlayerDefaultsSync
import com.phonelauncher.engine.gameoptions.PresetState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NewInstanceDefaultsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Test
    fun newInstanceDefaultsWritesPresetAndPlayerOptions() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.settings.update {
            it.copy(
                launchDefaults = LaunchDefaults(
                    defaultPreset = GamePreset.QUALITY.name,
                    defaultFov = 95,
                    defaultBrightnessPercent = 100,
                    defaultGuiScale = 3,
                    defaultViewBobbing = false,
                    defaultAutoJump = true,
                ),
            )
        }
        val created = w.instances.create("Fresh", "1.21.10", Loader.FABRIC, "0.16.10")
        val applier = NewInstanceDefaultsApplier(w.settings, w.instances, w.paths, w.profiler, dispatcher)

        applier.apply(created)

        val saved = w.instances.get(created.id)!!
        val file = GameOptionsFile(w.paths.gameDir(created.id))
        val player = file.player("1.21.10")
        val settings = file.settings("1.21.10")!!
        assertEquals(PresetState.Is(GamePreset.QUALITY), file.presetState("1.21.10", saved.settings.resolutionScalePercent, w.profiler.current().screenShortSidePx))
        assertFalse("preset has vsync off", settings.vsync)
        assertEquals(90, settings.maxFps)
        assertEquals(95, player.fovDegrees)
        assertEquals(1.0, player.brightness, 0.01)
        assertEquals(3, player.guiScale)
        assertFalse(player.viewBobbing)
        assertEquals(true, player.autoJump)

        // New instances continue following later global FOV changes until overridden per instance.
        PlayerDefaultsSync.apply(
            File(w.paths.instancesDir, created.id),
            w.paths.gameDir(created.id),
            "1.21.10",
            LaunchDefaults(defaultFov = 105).toPlayerDefaults(),
        )
        assertEquals(105, file.player("1.21.10").fovDegrees)
    }

    @Test
    fun globalFovAppliesToExistingUntouchedInstanceOnSync() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val existing = w.instances.create("Existing", "1.21.10", Loader.FABRIC, "0.16.10")
        val gameDir = w.paths.gameDir(existing.id).apply { mkdirs() }
        File(gameDir, "options.txt").writeText("fov:0.0\n")

        PlayerDefaultsSync.apply(
            File(w.paths.instancesDir, existing.id),
            gameDir,
            "1.21.10",
            LaunchDefaults(defaultFov = 95).toPlayerDefaults(),
        )
        assertEquals(95, GameOptionsFile(gameDir).player("1.21.10").fovDegrees)
    }
}
