package com.phonelauncher.app.domain

import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

class CompatContexts @Inject constructor(
    private val profiler: DeviceProfiler,
    private val autoSetup: AutoSetup,
    private val engine: Engine,
    private val mods: ModInstaller,
    private val settings: SettingsRepository,
    private val launchHistory: LaunchHistory,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun forInstance(instance: Instance): CompatContext = withContext(io) {
        val device = profiler.current()
        val installed = mods.installed(instance)
        val modCount = installed.count { it.enabled }
        val history = launchHistory.forDevice(device.deviceKey, instance.minecraftVersion, instance.loader)
        val defaults = settings.settings.first().launchDefaults
        CompatContext(
            instance = instance,
            device = device,
            config = autoSetup.recommend(device, instance, history, modCount, installed).withOverrides(instance.settings, defaults),
            javaMajorVersion = instance.settings.runtimeOverride ?: instance.javaMajorVersion ?: guessJavaMajor(instance.minecraftVersion),
            installedMods = installed,
            renderers = engine.renderers(),
        )
    }
}
