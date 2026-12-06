package com.phonelauncher.app.domain

import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.GameVersion
import com.phonelauncher.engine.gameoptions.PlayerDefaults
import com.phonelauncher.engine.gameoptions.PlayerDefaultsSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Extracts the global player options synced to instances. */
fun LaunchDefaults.toPlayerDefaults(): PlayerDefaults = PlayerDefaults(
    fovDegrees = defaultFov,
    brightnessPercent = defaultBrightnessPercent,
    guiScale = defaultGuiScale,
    viewBobbing = defaultViewBobbing,
    autoJump = defaultAutoJump,
)

/** Writes the user's "new instance" defaults (preset, FOV, player options) into a freshly created instance. */
@Singleton
class NewInstanceDefaultsApplier @Inject constructor(
    private val settings: SettingsRepository,
    private val instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val profiler: DeviceProfiler,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun apply(instance: Instance) {
        val defaults = settings.settings.first().launchDefaults
        if (!defaults.hasGameDefaults()) return
        withContext(io) {
            val gameDir = paths.gameDir(instance.id)
            val file = GameOptionsFile(gameDir)
            val version = instance.minecraftVersion
            val preset = defaults.defaultPreset?.let { name -> GamePreset.entries.firstOrNull { it.name == name } }
            if (preset != null && GameVersion(version).known) {
                val reset = GameOptionsFile.resetsOnFirstLaunch(version, file.text())
                file.apply(preset, version)
                val shortSide = runCatching { profiler.current().screenShortSidePx }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                val percent = defaults.resolutionScalePercent ?: preset.resolutionPercent(shortSide)
                instances.edit(instance.id) {
                    it.copy(
                        settings = it.settings.copy(
                            resolutionScalePercent = percent,
                            maxFps = null,
                            gameSettingsCustom = false,
                            graphicsReapply = if (reset) preset.settings.graphics.name else null,
                        ),
                    )
                }
            }
            PlayerDefaultsSync.applyNewInstance(File(paths.instancesDir, instance.id), gameDir, version, defaults.toPlayerDefaults())
        }
    }

    private fun LaunchDefaults.hasGameDefaults(): Boolean =
        defaultPreset != null || defaultFov != null || defaultBrightnessPercent != null ||
            defaultGuiScale != null || defaultViewBobbing != null || defaultAutoJump != null
}
