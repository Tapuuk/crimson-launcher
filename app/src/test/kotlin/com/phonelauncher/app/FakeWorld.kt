package com.phonelauncher.app

import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.ContentDownloads
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.ModRecheck
import com.phonelauncher.app.fake.FakeAccountManager
import com.phonelauncher.app.fake.FakeAutoSetup
import com.phonelauncher.app.fake.FakeCompatChecker
import com.phonelauncher.app.fake.FakeCompatHistory
import com.phonelauncher.app.fake.FakeCrashDoctor
import com.phonelauncher.app.fake.FakeDeviceProfiler
import com.phonelauncher.app.fake.FakeDiagnosticsRecorder
import com.phonelauncher.app.fake.FakeEngine
import com.phonelauncher.app.fake.FakeFixApplier
import com.phonelauncher.app.fake.FakeFixHistory
import com.phonelauncher.app.fake.FakeHeapPolicy
import com.phonelauncher.app.fake.FakeInstanceInstaller
import com.phonelauncher.app.fake.FakeInstanceRepository
import com.phonelauncher.app.fake.FakeLaunchHistory
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.fake.FakeModInstaller
import com.phonelauncher.app.fake.FakeModRepository
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.app.fake.FakeSessionStore
import com.phonelauncher.app.fake.FakeSettingsRepository
import com.phonelauncher.app.fake.FakeTiming
import com.phonelauncher.app.fake.FakeVersionRepository
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.crashdoctor.FixClock
import com.phonelauncher.app.ui.firstrun.FirstRunProgress
import com.phonelauncher.app.ui.icons.InstanceIconChanger
import com.phonelauncher.app.work.RunningInstalls
import com.phonelauncher.core.storage.InstanceIconStoreImpl
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.engine.controls.ControlLayoutLibrary
import com.phonelauncher.app.controls.ControlsLayoutFiles
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import com.phonelauncher.app.ui.logs.LogExport
import com.phonelauncher.app.ui.logs.LogUploader
import com.phonelauncher.core.net.MclogsClient
import java.io.File

/** Every fake wired by hand, with no artificial delays. */
class FakeWorld(root: File, private val scope: CoroutineScope, val io: CoroutineDispatcher) {
    val timing = FakeTiming().apply { scale = 0.0 }
    val paths = FakeLauncherPaths(root, io)
    val accounts = FakeAccountManager(timing)
    val gate = DownloadGate(accounts)
    val firstRunProgress = FirstRunProgress(root.resolve("first-run-step"), io)
    val profiler = FakeDeviceProfiler(timing)
    val heap = FakeHeapPolicy()
    /** What the launch's memory check reports; null lets every pack through. */
    var memoryShortfall: com.phonelauncher.core.model.MemoryShortfall? = null
    private val launchHeap = object : com.phonelauncher.core.model.HeapPolicy by heap {
        override fun memoryShortfall(device: com.phonelauncher.core.model.DeviceProfile, minecraftVersion: String, loader: com.phonelauncher.core.model.Loader, modCount: Int) = this@FakeWorld.memoryShortfall
    }
    val engine = FakeEngine(timing, paths, scope)
    val autoSetup = FakeAutoSetup(heap, engine)
    val instances = FakeInstanceRepository()
    val settings = FakeSettingsRepository()
    val launchHistory = FakeLaunchHistory()
    val mods = FakeModInstaller(timing, paths)
    val modRepo = FakeModRepository(timing)
    val compatHistory = FakeCompatHistory()
    val compat = FakeCompatChecker(timing, compatHistory)
    val contexts = CompatContexts(profiler, autoSetup, engine, mods, settings, launchHistory, io)
    val managedPacks = com.phonelauncher.content.modpack.ManagedPacks(paths, com.phonelauncher.content.mods.ModrinthApi(com.phonelauncher.content.http.ContentHttp(okhttp3.OkHttpClient(), io)), io)
    val modInfo = com.phonelauncher.content.mods.ModInfoStore(paths, io)
    val recheck = ModRecheck(mods, compat, contexts, paths, managedPacks, modInfo)
    val sessions = FakeSessionStore(paths, root.resolve("share"))
    val recorder = FakeDiagnosticsRecorder(paths, sessions)
    val doctor = FakeCrashDoctor(timing)
    val fixHistory = FakeFixHistory()
    val fixApplier = FakeFixApplier(instances, mods, timing, paths, fixHistory)
    var jarNames: Map<String, String> = emptyMap()
    /** Mod ids by jar file name, for files in the mods folder and in the download cache alike. */
    var jarIds: Map<String, List<String>> = emptyMap()
    /** Turned-off jars, which [ModIndex.index] leaves out and [ModIndex.declared] lists. */
    var disabledJars: Map<String, ModIndexEntry> = emptyMap()
    val modIndex = object : ModIndex {
        override suspend fun index(instance: Instance) = jarNames.map { (file, name) -> ModIndexEntry(file, null, name, emptyList(), emptyList()) }
        override suspend fun declared(instance: Instance) = index(instance).associateBy { it.fileName } + disabledJars
        override suspend fun reindex(instance: Instance) = index(instance)
        override suspend fun modIds(instance: Instance) = jarIds
        override suspend fun idsOf(jar: File) = jarIds[jar.name].orEmpty()
    }
    val versions = FakeVersionRepository(timing)
    val installer = FakeInstanceInstaller(timing, instances)
    val importer = FakeModpackImporter(timing, instances)
    val browserSignIn = BrowserSignIn(accounts, scope)
    /** Stands in for a `:game` process left from an earlier launcher process. */
    var gameProcessAlive = false
    val gameProcessThreads: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    var gameProcessKills = 0
    private val gameProcess = object : com.phonelauncher.app.launch.GameProcessCheck {
        override fun alive(): Boolean {
            gameProcessThreads += Thread.currentThread().name
            return gameProcessAlive
        }

        override fun kill(): Boolean {
            gameProcessKills++
            gameProcessAlive = false
            return true
        }
    }
    /** Whether a live game task exists to bring to the front. */
    var gameTaskLive = false
    var resumes = 0
    private val gameFront = com.phonelauncher.app.launch.GameFront { resumes++; gameTaskLive }
    val runningInstalls = kotlinx.coroutines.flow.MutableStateFlow<Map<String, com.phonelauncher.core.model.InstallProgress?>>(emptyMap())
    val installs = RunningInstalls { runningInstalls }
    val phoneSafeStore = FakePhoneSafeStore()
    val phoneSafe = PhoneSafeMode(
        phoneSafeStore, fixApplier, fixHistory, mods,
        ModDepsReader(JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), io), paths),
        FixClock { System.currentTimeMillis() },
    )
    val launcher: LaunchController = LaunchController(accounts, profiler, autoSetup, recorder, engine, instances, mods, launchHistory, { it }, installs, { edits }, paths, { error("no modpack importer in app tests") }, gameProcess, settings, doctor, { phoneSafe }, scope, io, heap = launchHeap, resumer = gameFront, compatHistory = compatHistory)
    val edits: ContentEdits = ContentEdits({ launcher }, installs)
    val retiredShortcuts = mutableListOf<String>()
    val renamedShortcuts = mutableListOf<String>()
    val ops = com.phonelauncher.app.instance.InstanceOps(
        instances, paths, launcher, installs, edits,
        object : com.phonelauncher.app.instance.ShortcutSync {
            override fun retire(instanceId: String) { retiredShortcuts += instanceId }
            override fun renamed(instance: Instance) { renamedShortcuts += instance.name }
        },
        scope, io,
    )
    val iconStore = InstanceIconStoreImpl(paths, io)
    val icons = InstanceIconChanger(instances, iconStore, io) { null }
    val layoutFiles = java.util.concurrent.ConcurrentHashMap<String, String>()
    val controlsLayouts = ControlsLayoutFiles(
        ControlLayoutLibrary(root.resolve("controls")), root.resolve("share"), io, { Triple(2400f, 1080f, 2.75f) },
        { uri -> layoutFiles[uri.toString()]?.byteInputStream() }, { it.lastPathSegment },
        { uri ->
            object : java.io.ByteArrayOutputStream() {
                override fun close() {
                    layoutFiles[uri.toString()] = toString(Charsets.UTF_8.name())
                }
            }
        },
    )
    val uploader = LogUploader(LogExport(accounts, root.resolve("share"), io), settings, MclogsClient(okhttp3.OkHttpClient(), io), io)

    fun downloads(sources: ModSources, checker: CompatChecker = compat, on: CoroutineScope = scope) =
        ContentDownloads(mods, checker, contexts, modIndex, sources, edits, on, io, paths = paths)

    fun browse(
        instanceId: String?,
        sources: ModSources,
        type: ProjectType = ProjectType.MOD,
        checker: CompatChecker = compat,
        downloads: ContentDownloads = downloads(sources, checker),
        dataPackTargets: DataPackTargets? = null,
    ) = BrowseViewModel(instanceId, type, null, instances, sources, checker, contexts, settings, downloads, modIndex, versions, dataPackTargets)
}
