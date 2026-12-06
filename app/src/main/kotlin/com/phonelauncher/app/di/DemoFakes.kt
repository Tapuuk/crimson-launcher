package com.phonelauncher.app.di

import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.VersionRepository
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Provider
import kotlin.jvm.optionals.getOrNull

/**
 * Fake contracts for the debug demo. Bound only in debug builds; [active] is fixed for the life
 * of the process, so every injection in one process sees the same side.
 */
interface DemoFakes {
    val active: Boolean
    val engine: Engine
    val deviceProfiler: DeviceProfiler
    val autoSetup: AutoSetup
    val heapPolicy: HeapPolicy
    val accountManager: AccountManager
    val versionRepository: VersionRepository
    val instanceInstaller: InstanceInstaller
    val modRepository: ModRepository
    val modInstaller: ModInstaller
    val modpackImporter: ModpackImporter
    val compatChecker: CompatChecker
    val compatHistory: CompatHistory
    val crashDoctor: CrashDoctor
    val sessionStore: SessionStore
    val diagnosticsRecorder: DiagnosticsRecorder
    val fixApplier: FixApplier
    val fixHistory: FixHistory
    val instanceRepository: InstanceRepository
    val settingsRepository: SettingsRepository
    val launchHistory: LaunchHistory
    val launcherPaths: LauncherPaths
}

/** The demo's fake when the demo is on, otherwise the real binding. */
internal inline fun <T> Optional<DemoFakes>.pick(real: Provider<out T>, fake: (DemoFakes) -> T): T =
    getOrNull()?.takeIf { it.active }?.let(fake) ?: real.get()

@Module
@InstallIn(SingletonComponent::class)
interface DemoFakesModule {
    @BindsOptionalOf
    fun demoFakes(): DemoFakes
}
