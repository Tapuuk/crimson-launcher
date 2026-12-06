package com.phonelauncher.app.debug

import com.phonelauncher.app.controls.ControlsLayoutFiles
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.ContentDownloads
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.instance.InstanceOps
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.PhoneSafeStore
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.VersionRepository
import com.phonelauncher.core.net.NetworkGuard
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Lets instrumented tests reach the app's real graph without a Hilt test runner. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugGraph {
    fun startup(): Startup
    fun paths(): LauncherPaths
    fun instances(): InstanceRepository
    fun accounts(): AccountManager
    fun profiler(): DeviceProfiler
    fun installer(): InstanceInstaller
    fun mods(): ModRepository
    fun importer(): ModpackImporter
    fun doctor(): CrashDoctor
    fun sessions(): SessionStore
    fun controlsLayouts(): ControlsLayoutFiles
    fun engine(): Engine
    fun installWork(): InstallWork
    fun downloadGate(): DownloadGate
    fun recorder(): DiagnosticsRecorder
    fun modInstaller(): ModInstaller
    fun fixApplier(): FixApplier
    fun fixHistory(): FixHistory
    fun networkGuard(): NetworkGuard
    fun launcher(): LaunchController
    fun contentEdits(): ContentEdits
    fun settings(): SettingsRepository
    fun skins(): SkinLibrary
    fun autoSetup(): AutoSetup
    fun heapPolicy(): HeapPolicy
    fun modIndex(): com.phonelauncher.core.model.ModIndex
    fun iconChanger(): com.phonelauncher.app.ui.icons.InstanceIconChanger
    fun instanceOps(): InstanceOps
    fun phoneSafe(): PhoneSafeMode
    fun phoneSafeStore(): PhoneSafeStore
    fun managedPacks(): ManagedPacks
    fun versions(): VersionRepository
    fun modSources(): ModSources
    fun compatContexts(): CompatContexts
    fun contentDownloads(): ContentDownloads
    fun compat(): CompatChecker
    fun downloader(): Downloader
    fun browserDownloads(): com.phonelauncher.app.domain.BrowserDownloadController
}
