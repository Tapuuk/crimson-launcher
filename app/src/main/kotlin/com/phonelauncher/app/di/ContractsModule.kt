package com.phonelauncher.app.di

import com.phonelauncher.auth.MicrosoftAccountManager
import com.phonelauncher.autosetup.AutoSetupImpl
import com.phonelauncher.autosetup.HeapPolicyImpl
import com.phonelauncher.compat.DefaultCompatChecker
import com.phonelauncher.compat.history.RoomCompatHistory
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.install.Lwjgl3ifyProfiles
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.files.NotifyingFixApplier
import com.phonelauncher.app.files.NotifyingModInstaller
import com.phonelauncher.content.mods.AtlauncherRepository
import com.phonelauncher.content.mods.TechnicRepository
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.PhoneSafeStore
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.LaunchPreparer
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.VersionRepository
import com.phonelauncher.core.net.DownloaderImpl
import com.phonelauncher.core.storage.DeviceProfileStoreImpl
import com.phonelauncher.core.storage.FixHistoryImpl
import com.phonelauncher.core.storage.PhoneSafeStoreImpl
import com.phonelauncher.core.storage.InstanceIconStoreImpl
import com.phonelauncher.core.storage.InstanceRepositoryImpl
import com.phonelauncher.core.storage.LaunchHistoryImpl
import com.phonelauncher.core.storage.LauncherPathsImpl
import com.phonelauncher.core.storage.SettingsRepositoryImpl
import com.phonelauncher.crashdoctor.DefaultCrashDoctor
import com.phonelauncher.crashdoctor.BackupCleaningInstanceRepository
import com.phonelauncher.crashdoctor.DefaultFixApplier
import com.phonelauncher.crashdoctor.FixBackups
import com.phonelauncher.device.DeviceProfilerImpl
import com.phonelauncher.diagnostics.FileSessionStore
import com.phonelauncher.diagnostics.SessionRecorder
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Provider
import kotlin.jvm.optionals.getOrNull

/** Every :core:model contract bound to its real module, or to the demo's fake. The engine sits in [EngineModule]. */
@Module
@InstallIn(SingletonComponent::class)
object ContractsModule {
    @Provides fun deviceProfiler(real: Provider<DeviceProfilerImpl>, demo: Optional<DemoFakes>): DeviceProfiler = demo.pick(real) { it.deviceProfiler }
    @Provides fun autoSetup(real: Provider<AutoSetupImpl>, demo: Optional<DemoFakes>): AutoSetup = demo.pick(real) { it.autoSetup }
    @Provides fun heapPolicy(real: Provider<HeapPolicyImpl>, demo: Optional<DemoFakes>): HeapPolicy = demo.pick(real) { it.heapPolicy }
    @Provides fun accountManager(real: Provider<MicrosoftAccountManager>, demo: Optional<DemoFakes>): AccountManager = demo.pick(real) { it.accountManager }
    @Provides fun versionRepository(real: Provider<MojangVersionRepository>, demo: Optional<DemoFakes>): VersionRepository = demo.pick(real) { it.versionRepository }
    @Provides fun instanceInstaller(real: Provider<DefaultInstanceInstaller>, demo: Optional<DemoFakes>): InstanceInstaller = demo.pick(real) { it.instanceInstaller }
    @Provides fun modRepository(real: Provider<ModrinthRepository>, demo: Optional<DemoFakes>): ModRepository = demo.pick(real) { it.modRepository }
    @Provides fun modSources(
        modrinth: ModRepository,
        atlauncher: Provider<AtlauncherRepository>,
        technic: Provider<TechnicRepository>,
        demo: Optional<DemoFakes>,
    ): ModSources {
        val real = demo.getOrNull()?.active != true
        return ModSources(
            listOfNotNull(
                modrinth,
                atlauncher.takeIf { real }?.get(),
                technic.takeIf { real }?.get(),
            ),
        )
    }
    @Provides fun modInstaller(real: Provider<DefaultModInstaller>, demo: Optional<DemoFakes>, changes: GameFilesChanges): ModInstaller =
        NotifyingModInstaller(demo.pick(real) { it.modInstaller }, changes)
    @Provides fun modpackImporter(real: Provider<DefaultModpackImporter>, demo: Optional<DemoFakes>): ModpackImporter = demo.pick(real) { it.modpackImporter }
    @Provides fun compatChecker(real: Provider<DefaultCompatChecker>, demo: Optional<DemoFakes>): CompatChecker = demo.pick(real) { it.compatChecker }
    @Provides fun compatHistory(real: Provider<RoomCompatHistory>, demo: Optional<DemoFakes>): CompatHistory = demo.pick(real) { it.compatHistory }
    @Provides fun crashDoctor(real: Provider<DefaultCrashDoctor>, demo: Optional<DemoFakes>): CrashDoctor = demo.pick(real) { it.crashDoctor }
    @Provides fun sessionStore(real: Provider<FileSessionStore>, demo: Optional<DemoFakes>): SessionStore = demo.pick(real) { it.sessionStore }
    @Provides fun diagnosticsRecorder(real: Provider<SessionRecorder>, demo: Optional<DemoFakes>): DiagnosticsRecorder = demo.pick(real) { it.diagnosticsRecorder }
    @Provides fun fixApplier(real: Provider<DefaultFixApplier>, demo: Optional<DemoFakes>, changes: GameFilesChanges): FixApplier =
        NotifyingFixApplier(demo.pick(real) { it.fixApplier }, changes)
    @Provides fun fixHistory(real: Provider<FixHistoryImpl>, demo: Optional<DemoFakes>): FixHistory = demo.pick(real) { it.fixHistory }
    @Provides fun phoneSafeStore(real: PhoneSafeStoreImpl): PhoneSafeStore = real
    @Provides fun downloader(real: DownloaderImpl, wrapper: Optional<DownloaderWrapper>): Downloader =
        wrapper.getOrNull()?.wrap(real) ?: real
    @Provides fun instanceRepository(real: Provider<InstanceRepositoryImpl>, demo: Optional<DemoFakes>, backups: Provider<FixBackups>): InstanceRepository =
        demo.pick(Provider<InstanceRepository> { BackupCleaningInstanceRepository(real.get(), backups.get()) }) { it.instanceRepository }
    @Provides fun settingsRepository(real: Provider<SettingsRepositoryImpl>, demo: Optional<DemoFakes>): SettingsRepository = demo.pick(real) { it.settingsRepository }
    @Provides fun launchHistory(real: Provider<LaunchHistoryImpl>, demo: Optional<DemoFakes>): LaunchHistory = demo.pick(real) { it.launchHistory }
    @Provides fun launcherPaths(real: Provider<LauncherPathsImpl>, demo: Optional<DemoFakes>): LauncherPaths = demo.pick(real) { it.launcherPaths }
    @Provides fun launchPreparer(real: Provider<Lwjgl3ifyProfiles>, demo: Optional<DemoFakes>): LaunchPreparer = demo.pick(real) { LaunchPreparer { i -> i } }
}

/** Contracts only real modules use; the demo has no fakes for them. */
@Module
@InstallIn(SingletonComponent::class)
abstract class InternalContractsModule {
    @Binds abstract fun modIndex(impl: JarModIndex): ModIndex
    @Binds abstract fun deviceProfileStore(impl: DeviceProfileStoreImpl): DeviceProfileStore
    @Binds abstract fun instanceIconStore(impl: InstanceIconStoreImpl): InstanceIconStore
}
