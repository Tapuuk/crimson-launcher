package com.phonelauncher.app.ui.instance

import com.phonelauncher.core.model.JvmArgsText
import com.phonelauncher.app.domain.raisedFor
import com.phonelauncher.compat.index.ModJava
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.PhoneSafeStore
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.controls.ControlsLayoutFiles
import com.phonelauncher.app.controls.LayoutImport
import com.phonelauncher.engine.controls.SavedLayout
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.ui.home.groupName
import com.phonelauncher.app.domain.displayName
import com.phonelauncher.app.domain.guessJavaMajor
import com.phonelauncher.app.domain.namesByFile
import com.phonelauncher.app.domain.runnableFor
import com.phonelauncher.app.domain.unrunnablePick
import com.phonelauncher.app.domain.withOverrides
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.SkippedPick
import com.phonelauncher.app.ui.icons.InstanceIconChanger
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.MaxFps
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.GameVersion
import com.phonelauncher.engine.launch.MaxFpsOption
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.IoDispatcher
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import com.phonelauncher.app.ui.text.isApplicable
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.SavedIcon
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.app.domain.HeatHint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

data class InstanceSettingsUi(
    /** What auto-setup picks with no overrides; shown as "Auto (recommended)". */
    val auto: LaunchConfig,
    /** What the next launch will use. */
    val effective: LaunchConfig,
    val renderers: List<RendererCapability>,
    /** The player's saved renderer when this version can't run it; launches use Auto. */
    val unrunnablePick: SkippedPick? = null,
    val heapMin: Int,
    val heapMax: Int,
    val heapDefault: Int,
    val settings: InstanceSettings,
    val heapTooLow: Boolean,
    /** The global Instance defaults; the instance's own settings win over them. */
    val defaults: LaunchDefaults = LaunchDefaults(),
    /** Java major the game asks for. */
    val javaRequired: Int = 21,
    /** Names of the mods that need a newer Java than the game does; [javaRequired] already counts them. */
    val javaRaisedBy: List<String> = emptyList(),
    /** The saved controls layouts the instance can start with, besides the default one. */
    val controlsLayouts: List<SavedLayout> = emptyList(),
    /** The phone has a sustained performance mode, so its setting shows. */
    val sustainedSupported: Boolean = false,
)

sealed interface InstanceEvent {
    data object SaveFailed : InstanceEvent
    data object LoadFailed : InstanceEvent
    data class FixUndone(val fix: Fix, val notRestored: List<String>) : InstanceEvent
    data object UndoFailed : InstanceEvent
    data object IconFailed : InstanceEvent
    data class Busy(val gameRunning: Boolean) : InstanceEvent
    data class LayoutImported(val name: String, val imported: Int, val skipped: Int) : InstanceEvent
    data object LayoutImportFailed : InstanceEvent
    data object LayoutNeedsNewerApp : InstanceEvent
    data object LayoutShareFailed : InstanceEvent
    data class ShareLayout(val file: java.io.File) : InstanceEvent
    data object LayoutSaved : InstanceEvent
    data object LayoutSaveFailed : InstanceEvent
}

data class InstanceUiState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val error: Boolean = false,
    val instance: Instance? = null,
    val mods: List<InstalledMod> = emptyList(),
    val settings: InstanceSettingsUi? = null,
    val launch: LaunchState = LaunchState.Idle,
    /** Fixes still in effect, newest first; each can be undone from the Settings tab. */
    val fixes: List<FixRecord> = emptyList(),
    val busyFixId: String? = null,
    /** Mod names the jars declare, by file name, for files with no known project. */
    val jarNames: Map<String, String> = emptyMap(),
    val heat: HeatHint? = null,
    /** Set when the pack needs more memory than the phone can give the game. */
    val memoryShortfall: MemoryShortfall? = null,
    /** Signed-in accounts, for Play as; [defaultAccount] is the one picked in Accounts. */
    val accounts: List<Account> = emptyList(),
    val defaultAccount: Account? = null,
    /** Every group in use, for Change group. */
    val groups: List<String> = emptyList(),
    /** Mods disabled because they crashed the game, and mods offered for disabling. */
    val phoneSafe: List<PhoneSafeEntry> = emptyList(),
    /** The phone-safe mod key an action is running for. */
    val phoneSafeBusy: String? = null,
    /** Whether the player left the Mods tab's phone-safe section open for this instance. */
    val phoneSafeOpen: Boolean = false,
) {
    /** Who Play starts the game as. */
    val playAs: Account? get() = (instance?.settings ?: InstanceSettings()).playAs(accounts, defaultAccount)
    /** The notice shows while a disabled or suggested mod is one the player hasn't dismissed. */
    val phoneSafeNotice: Boolean get() = phoneSafe.any { !it.seen }

    fun nameOf(mod: InstalledMod): String = mod.displayName(jarNames)

    /** Turned-off mods don't load, so they count only as off. */
    fun count(level: Level) = mods.count { it.enabled && (it.verdict?.level ?: Level.UNKNOWN) == level }
    val off: Int get() = mods.count { !it.enabled }
}

@HiltViewModel(assistedFactory = InstanceViewModel.Factory::class)
class InstanceViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val profiler: DeviceProfiler,
    private val autoSetup: AutoSetup,
    private val heap: HeapPolicy,
    private val engine: Engine,
    private val launcher: LaunchController,
    private val fixHistory: FixHistory,
    private val fixApplier: FixApplier,
    private val modIndex: ModIndex,
    private val sessions: SessionStore,
    private val appSettings: SettingsRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val icons: InstanceIconChanger,
    @param:AppScope private val appScope: CoroutineScope,
    private val accountManager: AccountManager,
    private val phoneSafeMode: PhoneSafeMode,
    private val phoneSafeStore: PhoneSafeStore,
    private val edits: ContentEdits,
    private val controlsLayouts: ControlsLayoutFiles,
    private val modJava: ModJava? = null,
    private val paths: LauncherPaths? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): InstanceViewModel
    }

    private var newestSession: SessionSummary? = null

    @Volatile
    private var fileCap: FileCap? = null
    private val _state = MutableStateFlow(InstanceUiState())
    val state: StateFlow<InstanceUiState> = _state.asStateFlow()
    private val _events = Channel<InstanceEvent>(Channel.BUFFERED)
    val events: Flow<InstanceEvent> = _events.receiveAsFlow()
    private val writes = Mutex()
    /** Settings writes started and not yet stored; while any are, the page shows its own newer settings. */
    private val pendingWrites = AtomicInteger()
    private var jvmArgsJob: Job? = null
    private var pendingJvmArgs: String? = null
    private var reloadJob: Job? = null
    private var pruneJob: Job? = null
    private var modJavaJob: Job? = null
    private var jarNamesJob: Job? = null

    init {
        refresh()
        viewModelScope.launch { launcher.state.collect { l -> _state.update { it.copy(launch = l) } } }
        viewModelScope.launch {
            instances.instances().catch { emit(emptyList()) }.collect { list ->
                _state.update { it.copy(groups = list.mapNotNull { i -> i.settings.group }.distinct().sortedWith(Collator.getInstance())) }
                list.firstOrNull { it.id == instanceId }?.let(::adopt)
            }
        }
        viewModelScope.launch {
            // Offline players only while offline play is unlocked, as in Launch as.
            combine(accountManager.accounts, accountManager.active, accountManager.offlineUnlocked) { list, active, unlocked ->
                list.filter { !it.isOffline || unlocked } to active
            }.collect { (list, active) -> _state.update { it.copy(accounts = list, defaultAccount = active) } }
        }
        viewModelScope.launch {
            appSettings.settings.map { instanceId in it.phoneSafeOpen }.distinctUntilChanged()
                .collect { open -> _state.update { it.copy(phoneSafeOpen = open) } }
        }
        viewModelScope.launch {
            phoneSafeStore.observe(instanceId).collect { all ->
                val shown = all.filter { it.kind != PhoneSafeKind.KEEP }
                if (shown != _state.value.phoneSafe) {
                    _state.update { it.copy(phoneSafe = shown) }
                    if (!_state.value.loading) refresh()
                }
            }
        }
    }

    val savedIcons: StateFlow<List<SavedIcon>> = icons.savedIcons
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refreshSavedIcons() {
        viewModelScope.launch { icons.refreshSaved() }
    }

    fun savedIconKeyForLegacy(id: String): String? = icons.savedKeyForLegacy(id)

    fun deleteSavedIcon(key: String) {
        viewModelScope.launch { icons.deleteSaved(key) }
    }

    fun setIcon(id: String, key: String) {
        _state.update { s -> s.copy(instance = s.instance?.takeIf { it.id == id }?.copy(icon = key) ?: s.instance) }
        viewModelScope.launch {
            if (!icons.set(id, key)) {
                _events.send(InstanceEvent.SaveFailed)
                refresh()
            }
        }
    }

    fun setIconImage(id: String, uri: Uri) {
        viewModelScope.launch {
            if (!icons.setImage(id, uri)) _events.send(InstanceEvent.IconFailed)
        }
    }

    fun setIconFrame(id: String, frame: IconFrame?) {
        _state.update { s -> s.copy(instance = s.instance?.takeIf { it.id == id }?.copy(iconFrame = frame) ?: s.instance) }
        viewModelScope.launch {
            if (!icons.setFrame(id, frame)) {
                _events.send(InstanceEvent.SaveFailed)
                refresh()
            }
        }
    }

    fun refresh() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            try {
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.instance == null) _state.update { it.copy(loading = false, error = true) }
                else _events.send(InstanceEvent.LoadFailed)
            }
        }
    }

    private suspend fun reload() {
        val instance = instances.get(instanceId) ?: run {
            _state.update { it.copy(loading = false, missing = true) }
            return
        }
        val (installedMods, device, defaults, savedLayouts, latestSession, allFixes) = coroutineScope {
            val modsDeferred = async(io) { mods.installed(instance) }
            val deviceDeferred = async(io) { profiler.current() }
            val defaultsDeferred = async { appSettings.settings.first().launchDefaults }
            val layoutsDeferred = async(io) { controlsLayouts.list() }
            val sessionDeferred = async {
                runCatching { sessions.sessions(instanceId).first().maxByOrNull { s -> s.startedAtEpochMs } }
                    .onFailure { e -> if (e is CancellationException) throw e }
                    .getOrNull()
            }
            val fixesDeferred = async(io) { fixHistory.forInstance(instanceId) }
            ReloadData(
                mods = modsDeferred.await(),
                device = deviceDeferred.await(),
                defaults = defaultsDeferred.await(),
                layouts = layoutsDeferred.await(),
                latestSession = sessionDeferred.await(),
                fixes = fixesDeferred.await(),
            )
        }
        val enabledModCount = installedMods.count { it.enabled }
        val auto = withContext(io) { autoSetup.recommend(device, instance.copy(settings = InstanceSettings()), modCount = enabledModCount, mods = installedMods) }
        val min = heap.minHeapMb()
        val max = maxOf(heap.maxHeapMb(device), min)
        val effective = auto.withOverrides(instance.settings.runnableFor(instance.minecraftVersion, engine.renderers()), defaults)
        newestSession = latestSession
        val cap = readFileCap(instance)
        val fixes = allFixes
            .filter { it.undoneAtEpochMs == null && it.fix.isApplicable() && it.origin != PhoneSafeMode.ORIGIN }
            .sortedByDescending { it.appliedAtEpochMs }
        _state.update { cur ->
            val keepOptimistic = (pendingWrites.get() > 0 || pendingJvmArgs != null) && cur.instance?.id == instance.id
            val shownSettings = if (keepOptimistic) cur.settings?.settings ?: instance.settings else instance.settings
            val shownInstance = if (keepOptimistic) instance.copy(settings = shownSettings) else instance
            val shownEffective = if (keepOptimistic) auto.withOverrides(shownSettings.runnableFor(instance.minecraftVersion, engine.renderers()), defaults) else effective
            cur.copy(
                loading = false,
                error = false,
                fixes = fixes,
                instance = shownInstance,
                mods = installedMods.sortedBy { m -> (m.metadata?.projectTitle ?: m.metadata?.name ?: m.fileName).lowercase() },
                settings = InstanceSettingsUi(
                    auto = auto,
                    effective = shownEffective,
                    renderers = engine.renderers().filter { r -> r.minecraft.admits(instance.minecraftVersion) },
                    unrunnablePick = skippedPick(shownSettings, instance.minecraftVersion),
                    heapMin = min,
                    heapMax = max,
                    heapDefault = auto.heapMb,
                    settings = shownSettings,
                    heapTooLow = heap.isTooLowForMods(shownEffective.heapMb),
                    defaults = defaults,
                    javaRequired = instance.javaMajorVersion ?: guessJavaMajor(instance.minecraftVersion),
                    javaRaisedBy = emptyList(),
                    controlsLayouts = savedLayouts,
                    sustainedSupported = device.sustainedPerformanceSupported,
                ),
                heat = heatHint(shownInstance, cap),
                memoryShortfall = heap.memoryShortfall(device, instance.minecraftVersion, instance.loader, enabledModCount),
            )
        }
        loadJarNames(instance)
        prunePhoneSafe(instance)
        loadModJava(instance, installedMods)
    }

    private fun loadJarNames(instance: Instance) {
        if (_state.value.mods.all { it.metadata?.projectTitle != null }) return
        jarNamesJob?.cancel()
        jarNamesJob = viewModelScope.launch {
            val names = modIndex.namesByFile(instance)
            _state.update { it.copy(jarNames = names) }
        }
    }

    private fun prunePhoneSafe(instance: Instance) {
        pruneJob?.cancel()
        pruneJob = viewModelScope.launch(io) {
            try {
                phoneSafeMode.prune(instance)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    private fun loadModJava(instance: Instance, installedMods: List<InstalledMod>) {
        val checker = modJava ?: return
        modJavaJob?.cancel()
        modJavaJob = viewModelScope.launch(io) {
            val raisedJava = try {
                checker.raisedFor(engine, instance, installedMods)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@launch
            val names = raisedJava.raisedBy.map { f ->
                installedMods.firstOrNull { it.fileName == f }?.let { m -> m.metadata?.projectTitle ?: m.metadata?.name } ?: f.removeSuffix(".jar")
            }
            _state.update { st ->
                val current = st.settings ?: return@update st
                if (current.javaRequired == raisedJava.major && current.javaRaisedBy == names) st
                else st.copy(settings = current.copy(javaRequired = raisedJava.major, javaRaisedBy = names))
            }
        }
    }

    fun setModEnabled(fileName: String, enabled: Boolean) {
        val instance = _state.value.instance ?: return
        fun mark(on: Boolean) = _state.update { s -> s.copy(mods = s.mods.map { if (it.fileName == fileName) it.copy(enabled = on) else it }) }
        mark(enabled)
        viewModelScope.launch {
            try {
                mods.setEnabled(instance, fileName, enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mark(!enabled)
                _events.send(InstanceEvent.SaveFailed)
            }
        }
    }

    fun setRenderer(id: RendererId?) = updateSettings { it.copy(rendererOverride = id) }

    fun setGraphicsApi(api: GraphicsApi?) = updateSettings { it.copy(graphicsApiOverride = api) }

    fun setHeapAuto(auto: Boolean) {
        val ui = _state.value.settings
        updateSettings { s ->
            val heap = if (auto) null else s.heapMbOverride ?: ui?.defaults?.maxHeapMb ?: ui?.heapDefault
            s.copy(heapMbOverride = heap).minWithinMax(ui)
        }
    }

    /** Snaps to 64 MB steps inside the HeapPolicy bounds. */
    fun setHeap(mb: Int) {
        val ui = _state.value.settings ?: return
        updateSettings { it.copy(heapMbOverride = snapHeap(mb, ui.heapMin, ui.heapMax)).minWithinMax(ui) }
    }

    /** Saved once typing pauses, so each keystroke doesn't rewrite the instance. */
    fun setExtraJvmArgs(text: String) {
        pendingJvmArgs = text
        jvmArgsJob?.cancel()
        jvmArgsJob = viewModelScope.launch {
            delay(JVM_ARGS_DEBOUNCE_MS)
            saveJvmArgs()
        }
    }

    private fun saveJvmArgs() {
        val text = pendingJvmArgs ?: return
        pendingJvmArgs = null
        updateSettings { s -> s.copy(extraJvmArgs = JvmArgsText.split(text)) }
    }

    /** A blank name takes the instance out of its group. */
    fun setGroup(name: String?) {
        val group = groupName(name, _state.value.groups)
        updateSettings { it.copy(group = group) }
    }

    /** null plays as the default account. */
    fun setAccount(accountId: String?) = updateSettings { it.copy(accountId = accountId) }

    /** null picks the runtime the game asks for. */
    fun setRuntime(major: Int?) = updateSettings { it.copy(runtimeOverride = major) }

    /** null follows the global default, else the maximum. */
    fun setMinHeap(mb: Int?) {
        val ui = _state.value.settings
        updateSettings { it.copy(minHeapMbOverride = mb).minWithinMax(ui) }
    }

    /** The page never keeps a minimum above the maximum the game gets: the instance's, else the default one, else auto-setup's. */
    private fun InstanceSettings.minWithinMax(ui: InstanceSettingsUi?): InstanceSettings {
        val max = heapMbOverride ?: ui?.defaults?.maxHeapMb ?: ui?.auto?.heapMb ?: return this
        return minHeapMbOverride?.takeIf { it > max }?.let { copy(minHeapMbOverride = max) } ?: this
    }

    fun setResolutionScale(percent: Int?) = updateSettings { it.copy(resolutionScalePercent = percent) }

    fun setSustainedPerformance(on: Boolean?) = updateSettings { it.copy(sustainedPerformance = on) }

    fun setEnv(env: Map<String, String>) = updateSettings { it.copy(env = env) }

    fun setJvmArgsOverride(on: Boolean) = updateSettings { it.copy(jvmArgsOverride = on) }

    fun setEnvOverride(on: Boolean) = updateSettings { it.copy(envOverride = on) }

    /** Lists the saved layouts again; the game can save new ones while this page is open behind it. */
    fun refreshControlsLayouts() {
        viewModelScope.launch {
            val saved = controlsLayouts.list()
            _state.update { st -> st.copy(settings = st.settings?.copy(controlsLayouts = saved)) }
        }
    }

    /** null starts the game with the default layout. */
    fun setControlsLayout(id: String?) = updateSettings { it.copy(controlsLayout = id) }

    /** Saves a picked layout file as a new layout and has the instance start with it. */
    fun importControlsLayout(uri: Uri) {
        viewModelScope.launch {
            val r = when (val i = controlsLayouts.import(uri)) {
                is LayoutImport.Done -> i.result
                LayoutImport.NotALayout -> return@launch _events.send(InstanceEvent.LayoutImportFailed)
                LayoutImport.NeedsNewerApp -> return@launch _events.send(InstanceEvent.LayoutNeedsNewerApp)
            }
            val saved = controlsLayouts.list()
            _state.update { st -> st.copy(settings = st.settings?.copy(controlsLayouts = saved)) }
            setControlsLayout(r.layout.id)
            _events.send(InstanceEvent.LayoutImported(r.layout.name, r.imported, r.skipped))
        }
    }

    /** Writes layout [id], null for the default one called [defaultName], out for the share sheet. */
    fun shareControlsLayout(id: String?, defaultName: String) {
        viewModelScope.launch {
            _events.send(controlsLayouts.export(id, defaultName)?.let(InstanceEvent::ShareLayout) ?: InstanceEvent.LayoutShareFailed)
        }
    }

    /** Writes layout [id], null for the default one called [defaultName], to the file the player picked at [uri]. */
    fun saveControlsLayout(id: String?, defaultName: String, uri: Uri) {
        viewModelScope.launch {
            _events.send(if (controlsLayouts.saveTo(id, defaultName, uri)) InstanceEvent.LayoutSaved else InstanceEvent.LayoutSaveFailed)
        }
    }

    fun undoFix(record: FixRecord) {
        if (_state.value.busyFixId != null) return
        viewModelScope.launch {
            _state.update { it.copy(busyFixId = record.id) }
            try {
                val result = writes.withLock {
                    edits.edit(instanceId) { fixApplier.undo(record) }.also { fixHistory.markUndone(record.id, System.currentTimeMillis()) }
                }
                _state.update { it.copy(busyFixId = null) }
                _events.send(InstanceEvent.FixUndone(record.fix, result.skipped))
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _state.update { it.copy(busyFixId = null) }
                _events.send(InstanceEvent.Busy(e.gameRunning))
            } catch (e: Exception) {
                _state.update { it.copy(busyFixId = null) }
                _events.send(InstanceEvent.UndoFailed)
            }
        }
    }

    /** Saves arguments still waiting on the debounce, and starts the game once every pending write is stored. */
    fun play() {
        jvmArgsJob?.cancel()
        saveJvmArgs()
        appScope.launch {
            writes.withLock {}
            launcher.play(instanceId)
        }
    }

    override fun onCleared() = saveJvmArgs()

    fun setJoinOnLaunch(target: QuickPlay?) = updateSettings { it.copy(joinOnLaunch = target) }

    fun setMaxFps(fps: Int?) = updateSettings { it.copy(maxFps = fps) }

    /** Versions with no frame rate option get no hint, since the hint offers a lower Max framerate. */
    private fun heatHint(instance: Instance, fileCap: Int? = knownFileCap(instance)): HeatHint? {
        if (MaxFps.key(instance.minecraftVersion) == null) return null
        return HeatHint.of(newestSession, fileCap ?: instance.settings.maxFps, instance.settings.heatHintDismissedFor)
    }

    private fun knownFileCap(instance: Instance): Int? =
        fileCap?.takeIf { it.instanceId == instance.id && it.version == instance.minecraftVersion }?.maxFps

    /** The frame rate cap in the game's options.txt, read off the main thread; null without one below 260. */
    private suspend fun readFileCap(instance: Instance): Int? {
        if (paths == null || MaxFps.key(instance.minecraftVersion) == null || !GameVersion(instance.minecraftVersion).known) return null
        val cap = withContext(io) {
            GameOptionsFile(paths.gameDir(instance.id)).settings(instance.minecraftVersion)?.maxFps?.takeIf { it < 260 }
        }
        fileCap = FileCap(instance.id, instance.minecraftVersion, cap)
        return cap
    }

    private fun refreshHeat(instance: Instance) {
        viewModelScope.launch {
            val cap = readFileCap(instance)
            _state.update { cur ->
                val shown = cur.instance?.takeIf { it.id == instance.id && it.minecraftVersion == instance.minecraftVersion } ?: return@update cur
                cur.copy(heat = heatHint(shown, cap))
            }
        }
    }

    private data class FileCap(val instanceId: String, val version: String, val maxFps: Int?)

    fun applyHeatHint() {
        val hint = _state.value.heat ?: return
        val instance = _state.value.instance ?: return
        if (paths != null && GameVersion(instance.minecraftVersion).known) {
            viewModelScope.launch {
                try {
                    edits.edit(instance.id) {
                        withContext(io) {
                            GameOptionsFile(paths.gameDir(instance.id)).change(instance.minecraftVersion) { it.copy(maxFps = hint.suggestedMaxFps) }
                            MaxFpsOption.forget(java.io.File(paths.instancesDir, instance.id))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InstanceBusyException) {
                    _events.send(InstanceEvent.Busy(e.gameRunning))
                    return@launch
                } catch (e: Exception) {
                    _events.send(InstanceEvent.SaveFailed)
                    return@launch
                }
                updateSettings { it.copy(maxFps = null, gameSettingsCustom = true, heatHintDismissedFor = hint.sessionDir) }
            }
            return
        }
        updateSettings { it.copy(maxFps = hint.suggestedMaxFps, heatHintDismissedFor = hint.sessionDir) }
    }

    fun dismissHeatHint() {
        val hint = _state.value.heat ?: return
        updateSettings { it.copy(heatHintDismissedFor = hint.sessionDir) }
    }

    fun setPhoneSafe(on: Boolean) = updateSettings { it.copy(turnOffCrashingMods = on) }

    fun setPhoneSafeOpen(open: Boolean) {
        _state.update { it.copy(phoneSafeOpen = open) }
        viewModelScope.launch {
            appSettings.update { s -> s.copy(phoneSafeOpen = if (open) s.phoneSafeOpen + instanceId else s.phoneSafeOpen - instanceId) }
        }
    }

    fun undoPhoneSafe(key: String) = phoneSafeAction(key) { phoneSafeMode.undo(it, key) }

    fun disablePhoneSafe(key: String) = phoneSafeAction(key) { phoneSafeMode.disable(it, key) }

    fun dismissPhoneSafe() {
        viewModelScope.launch { runCatching { phoneSafeMode.dismiss(instanceId) }.onFailure { if (it is CancellationException) throw it } }
    }

    private fun phoneSafeAction(key: String, block: suspend (Instance) -> Unit) {
        if (_state.value.phoneSafeBusy != null) return
        viewModelScope.launch {
            _state.update { it.copy(phoneSafeBusy = key) }
            try {
                val instance = instances.get(instanceId) ?: return@launch
                edits.edit(instanceId) { block(instance) }
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _events.send(InstanceEvent.Busy(e.gameRunning))
            } catch (e: Exception) {
                _events.send(InstanceEvent.SaveFailed)
            } finally {
                _state.update { it.copy(phoneSafeBusy = null) }
            }
        }
    }

    private fun updateSettings(change: (InstanceSettings) -> InstanceSettings) {
        val instance = _state.value.instance ?: return
        val updated = instance.copy(settings = change(instance.settings))
        if (updated == instance) return
        show(updated)
        pendingWrites.incrementAndGet()
        // The app scope lets a write started just before the page closes finish.
        appScope.launch {
            var stored: Instance? = null
            try {
                // The change is applied to the stored record under the repository's lock, so what Home, the launch or the
                // Version page wrote since the page opened is kept.
                stored = writes.withLock { instances.edit(instanceId) { it.copy(settings = change(it.settings)) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(InstanceEvent.SaveFailed)
            } finally {
                pendingWrites.decrementAndGet()
            }
            stored?.let(::adopt)
        }
    }

    /** Takes in [stored] when it was changed elsewhere, unless this page has writes or typed arguments still to store. */
    private fun adopt(stored: Instance) {
        // The page can name itself while the rest of it loads, so the title and icon are there when the screen opens.
        if (_state.value.settings == null) {
            if (_state.value.instance != stored) _state.update { it.copy(instance = stored) }
            return
        }
        if (pendingWrites.get() == 0 && pendingJvmArgs == null && stored != _state.value.instance) show(stored)
    }

    private fun show(instance: Instance) {
        val ui = _state.value.settings ?: return
        val effective = ui.auto.withOverrides(instance.settings.runnableFor(instance.minecraftVersion, engine.renderers()), ui.defaults)
        val pick = skippedPick(instance.settings, instance.minecraftVersion)
        _state.update {
            it.copy(
                instance = instance,
                settings = ui.copy(settings = instance.settings, effective = effective, unrunnablePick = pick, heapTooLow = heap.isTooLowForMods(effective.heapMb)),
                heat = heatHint(instance),
            )
        }
        refreshHeat(instance)
    }

    private fun skippedPick(settings: InstanceSettings, minecraftVersion: String): SkippedPick? =
        unrunnablePick(settings, minecraftVersion, engine.renderers())?.let { SkippedPick(it, minecraftVersion) }

    companion object {
        const val JVM_ARGS_DEBOUNCE_MS = 600L

        fun snapHeap(mb: Int, min: Int, max: Int): Int {
            val step = HeapPolicy.STEP_MB
            val snapped = (mb / step.toFloat()).roundToInt() * step
            return snapped.coerceIn(min, max)
        }
    }
}

private data class ReloadData(
    val mods: List<InstalledMod>,
    val device: DeviceProfile,
    val defaults: LaunchDefaults,
    val layouts: List<SavedLayout>,
    val latestSession: SessionSummary?,
    val fixes: List<FixRecord>,
)
