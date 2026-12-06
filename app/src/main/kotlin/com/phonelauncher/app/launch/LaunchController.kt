package com.phonelauncher.app.launch

import android.util.Log
import com.phonelauncher.app.ui.icons.ImageMemory
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.app.work.RunningInstalls
import com.phonelauncher.content.install.InstallException
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.modpack.PendingUpdate
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.app.domain.FreshRuleVerdicts
import com.phonelauncher.app.domain.UnobtainableMods
import com.phonelauncher.app.domain.withAppSettings
import com.phonelauncher.app.domain.playTimeMs
import com.phonelauncher.app.domain.raisedFor
import com.phonelauncher.app.domain.requestedJavaMajor
import com.phonelauncher.app.domain.toPlayerDefaults
import com.phonelauncher.compat.index.ModJava
import com.phonelauncher.app.domain.runnableFor
import com.phonelauncher.app.domain.unrunnablePick
import com.phonelauncher.app.domain.withOverrides
import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import com.phonelauncher.engine.gameoptions.PlayerDefaultsSync
import com.phonelauncher.engine.gameoptions.Graphics
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.LaunchPreparer
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.NoMatchingRuntimeException
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.ProfileMismatchException
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.causeFix
import com.phonelauncher.core.model.modCulprits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

enum class LaunchStep { WAITING_FOR_CHANGE, CHECKING_ACCOUNT, PICKING_SETTINGS, STARTING, WAITING_FOR_PICTURE, UPDATING_MODS, TURNING_OFF_MODS, RAISING_MEMORY, FIXING_CAUSE }

sealed interface LaunchState {
    data object Idle : LaunchState
    /**
     * [crashedRenderer]: the renderer that crashed before its first picture, so this attempt uses [graphicsMode] instead.
     * [waitingFor]: what holds the instance while [step] is [LaunchStep.WAITING_FOR_CHANGE].
     * [skippedPick]: the player's renderer, which can't run this version, so Auto picked [graphicsMode].
     */
    data class Working(
        val instanceId: String,
        val instanceName: String,
        val step: LaunchStep,
        val graphicsMode: RendererId? = null,
        val crashedRenderer: RendererId? = null,
        val waitingFor: EditKind? = null,
        /** Mods disabled so far in this launch because they stopped the game. */
        val turnedOff: Int = 0,
        /** The heap, in MB, phone-safe mode raised to after the game filled its memory in this launch. */
        val memoryRaisedMb: Int? = null,
        val skippedPick: SkippedPick? = null,
    ) : LaunchState
    data class Playing(val instanceId: String, val instanceName: String, val turnedOff: Int = 0, val memoryRaisedMb: Int? = null) : LaunchState
    data class NoPicture(val instanceId: String, val instanceName: String, val current: RendererId, val next: RendererId?) : LaunchState
    /** [expiredFor]: the account whose sign-in ran out, so the sign-in page can say why it opened. */
    data class NeedsSignIn(val instanceId: String, val expiredFor: String? = null) : LaunchState
    /** No account is the default and the instance has no Play as, so the player picks one; Play then starts again with it. */
    data class ChooseAccount(val instanceId: String, val instanceName: String, val accounts: List<Account>, val quickPlay: QuickPlay?) : LaunchState
    /** The game made no progress for a while; the player stops it or keeps waiting. */
    data class Hung(val instanceId: String, val instanceName: String, val kind: HangKind) : LaunchState
    /** The pack needs more memory than the phone can give the game; Play anyway starts again with [accountId] and [quickPlay]. */
    data class LowMemory(
        val instanceId: String,
        val instanceName: String,
        val shortfall: MemoryShortfall,
        val accountId: String?,
        val quickPlay: QuickPlay?,
    ) : LaunchState
    data class Crashed(val instanceId: String, val sessionDir: String) : LaunchState
    data class Failed(val instanceId: String, val reason: FailReason, val detail: String? = null) : LaunchState
}

/** Play was pressed for [instanceId] while a game runs; [runningName] is the running game's instance, when known. */
data class CloseRunningGame(val instanceId: String, val runningName: String?)

data class SkippedPick(val renderer: RendererId, val minecraftVersion: String)

/** [PREPARE_FAILED] carries the reason to show in [LaunchState.Failed.detail] when there is one. */
enum class FailReason { NO_INSTANCE, INSTALLING, NOT_INSTALLED, WORLD_GONE, UPDATE_BROKEN, NO_RUNTIME, FILES_OUT_OF_STEP, ENGINE_ERROR, PREPARE_FAILED, ACCOUNT_CHECK_FAILED }

/**
 * Play: account check, auto-setup, diagnostics session, engine launch, then watch the game.
 * A crash before the first frame that points at the renderer tries the next renderer, unless the user picked one.
 * Any other crash goes to the crash screen. No picture after [firstFrameTimeoutMs] offers the next renderer.
 */
@Singleton
class LaunchController @Inject constructor(
    private val accounts: AccountManager,
    private val profiler: DeviceProfiler,
    private val autoSetup: AutoSetup,
    private val recorder: DiagnosticsRecorder,
    private val engine: Engine,
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val launchHistory: LaunchHistory,
    private val preparer: LaunchPreparer,
    private val installs: RunningInstalls,
    private val edits: Provider<ContentEdits>,
    private val paths: LauncherPaths,
    private val importer: Provider<DefaultModpackImporter>,
    private val gameProcess: GameProcessCheck,
    private val settings: SettingsRepository,
    private val crashDoctor: CrashDoctor,
    private val phoneSafe: Provider<PhoneSafeMode>,
    @param:AppScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val skins: SkinLibrary? = null,
    private val modJava: ModJava? = null,
    private val unobtainable: UnobtainableMods? = null,
    private val heap: HeapPolicy? = null,
    private val keepAlive: GameKeepAlive? = null,
    private val freshVerdicts: FreshRuleVerdicts? = null,
    private val resumer: GameFront? = null,
    private val compatHistory: CompatHistory? = null,
) {
    var firstFrameTimeoutMs: Long = FIRST_FRAME_TIMEOUT_MS
    var hangPollMs: Long = HANG_POLL_MS
    var hangLoadingQuietMs: Long = HANG_LOADING_QUIET_MS
    var hangFrozenMs: Long = HANG_FROZEN_MS

    private val _state = MutableStateFlow<LaunchState>(LaunchState.Idle)
    val state: StateFlow<LaunchState> = _state.asStateFlow()

    init {
        if (keepAlive != null) {
            scope.launch {
                _state.map { it.keepAliveName() }.distinctUntilChanged().collect { name ->
                    if (name == null) keepAlive.stop() else keepAlive.start(name)
                }
            }
        }
    }

    private var job: Job? = null
    private var handle: GameHandle? = null
    private var skipToNext = false
    private val keepWaiting = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val hangAction = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)

    val busy: Boolean get() = job?.isActive == true

    @Volatile private var playing: String? = null

    private data class PlayRequest(val instanceId: String, val accountId: String?, val quickPlay: QuickPlay?, val acceptLowMemory: Boolean = false)

    private var pendingPlay: PlayRequest? = null
    private val _closeAsk = MutableStateFlow<CloseRunningGame?>(null)

    /** Set while Play waits for the user to close the game that is running. */
    val closeAsk: StateFlow<CloseRunningGame?> = _closeAsk.asStateFlow()

    /** Which instance the `:game` process runs; it outlives a killed launcher, so other instances stay editable. */
    private val runningRecord get() = File(paths.root, RUNNING_GAME_FILE)

    /**
     * [accountId] launches as that account instead of the active one (Prism's Launch as); [quickPlay] opens a
     * world or server for this launch instead of the instance's join-on-launch setting. While another game runs,
     * this asks through [closeAsk] first. A pack that needs more memory than the phone can give stops at
     * [LaunchState.LowMemory] unless [acceptLowMemory].
     */
    fun play(instanceId: String, accountId: String? = null, quickPlay: QuickPlay? = null, acceptLowMemory: Boolean = false) =
        start(PlayRequest(instanceId, accountId, quickPlay, acceptLowMemory), closeRunning = false)

    /** Closes the running game and starts the one [closeAsk] is about. */
    fun closeRunningGame() {
        val request = pendingPlay ?: return
        pendingPlay = null
        _closeAsk.value = null
        val previous = job?.takeIf { it.isActive }
        if (previous == null) {
            start(request, closeRunning = true)
        } else {
            scope.launch {
                previous.cancelAndJoin()
                _state.value = LaunchState.Idle
                start(request, closeRunning = true)
            }
        }
    }

    fun keepRunningGame() {
        pendingPlay = null
        _closeAsk.value = null
    }

    private fun start(request: PlayRequest, closeRunning: Boolean) {
        val instanceId = request.instanceId
        if (busy) {
            if (playing != instanceId) ask(request, playing) else if (gameShowing()) resumer?.resume()
            return
        }
        // Set before the check below, so an update that checks isRunning after this sees the game.
        playing = instanceId
        // A cancelled launch can still be ending after Play started the next one, so only the current job clears playing.
        // It starts once assigned, since the immediate dispatcher could otherwise finish it before job points to it.
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            try {
                if (closeRunning) {
                    withContext(io) { if (gameProcess.alive() && gameProcess.kill()) runningRecord.delete() }
                } else {
                    val (alive, recorded) = withContext(io) { gameProcess.alive().let { it to (if (it) readRecord() else null) } }
                    if (alive) {
                        if ((recorded == null || recorded == instanceId) && resumer?.resume() == true) {
                            return@launch
                        }
                        ask(request, recorded)
                        return@launch
                    }
                }
                // Fails at once while an install runs, rather than waiting the whole install out for the lock.
                if (instanceId in installs.runningInstances().first()) {
                    _state.value = LaunchState.Failed(instanceId, FailReason.INSTALLING)
                    return@launch
                }
                val name = instances.get(instanceId)?.name.orEmpty()
                edits.get().holdForGame(
                    instanceId,
                    onWait = { _state.value = LaunchState.Working(instanceId, name, LaunchStep.WAITING_FOR_CHANGE, waitingFor = it) },
                ) { guardedRun(instanceId, request.accountId, request.quickPlay, request.acceptLowMemory) }
            } finally {
                if (job === owner) playing = null
            }
        }
        job = launched
        launched.start()
    }

    private fun ask(request: PlayRequest, runningId: String?) {
        pendingPlay = request
        scope.launch {
            val runningName = runningId?.let { instances.get(it)?.name }
            if (pendingPlay === request) _closeAsk.value = CloseRunningGame(request.instanceId, runningName)
        }
    }

    private fun readRecord(): String? = runningRecord.takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }

    private suspend fun guardedRun(instanceId: String, accountId: String?, quickPlay: QuickPlay?, acceptLowMemory: Boolean) {
        // A modpack import, update or install rewrites the game's files, so the game can't start until it ends.
        val installing = instanceId in installs.runningInstances().first()
        var pending = withContext(io) { DefaultModpackImporter.pendingUpdate(paths, instanceId) }
        if (pending == PendingUpdate.RECOVERABLE && !installing) {
            pending = try {
                importer.get().recoverUpdate(instanceId)
                withContext(io) { DefaultModpackImporter.pendingUpdate(paths, instanceId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PendingUpdate.BROKEN
            }
        }
        val instance = instances.get(instanceId)
        val blocked = when {
            pending == PendingUpdate.BROKEN -> FailReason.UPDATE_BROKEN
            pending != null || installing -> FailReason.INSTALLING
            instance != null && !instance.installed && instance.modpackSource != null -> FailReason.INSTALLING
            instance != null && !instance.installed -> FailReason.NOT_INSTALLED
            else -> null
        }
        if (blocked != null) {
            _state.value = LaunchState.Failed(instanceId, blocked)
            return
        }
        if (quickPlay is QuickPlay.World && !withContext(io) { worldExists(instanceId, quickPlay) }) {
            _state.value = LaunchState.Failed(instanceId, FailReason.WORLD_GONE, quickPlay.folder)
            return
        }
        run(instanceId, accountId, quickPlay, acceptLowMemory)
    }

    /**
     * Whether [instanceId]'s game is starting or running. A live `:game` process left from a killed launcher counts
     * for the instance it recorded, also while another launch prepares; with no launch here, a process that recorded
     * none counts for every instance.
     */
    suspend fun isRunning(instanceId: String): Boolean {
        if (busy && playing == instanceId) return true
        // Until this launch has a game of its own, a live `:game` process is one left from a killed launcher.
        if (busy) return handle == null && withContext(io) { gameProcess.alive() && readRecord() == instanceId }
        return withContext(io) { gameProcess.alive() && (readRecord() ?: instanceId) == instanceId }
    }

    /** Whether this process's launch has a game up, as opposed to still preparing one. */
    private fun gameShowing(): Boolean =
        handle != null || _state.value.let { it is LaunchState.Playing || it is LaunchState.NoPicture || it is LaunchState.Hung }

    /** Brings a running game back to the front; false when none runs. */
    fun resumeRunningGame(): Boolean = resumer?.resume() == true

    /** Brings [instanceId]'s game back to the front if it is starting or running; false otherwise. */
    fun resumeIfRunning(instanceId: String): Boolean {
        if (busy) return playing == instanceId && gameShowing() && resumer?.resume() == true
        return gameProcess.alive() && (readRecord() ?: instanceId) == instanceId && resumer?.resume() == true
    }

    fun cancel() {
        job?.cancel()
        _state.value = LaunchState.Idle
    }

    fun tryNextMode() {
        skipToNext = true
        handle?.stop()
    }

    fun keepWaiting() {
        if (_state.value is LaunchState.Hung) {
            hangAction.tryEmit(false)
            resumer?.resume()
            return
        }
        val s = _state.value as? LaunchState.NoPicture ?: return
        _state.value = LaunchState.Working(s.instanceId, s.instanceName, LaunchStep.WAITING_FOR_PICTURE, s.current)
        keepWaiting.tryEmit(Unit)
        resumer?.resume()
    }

    /** Stops a game that stopped responding; its log then goes through the crash doctor like a crash's. */
    fun stopHung() {
        if (_state.value is LaunchState.Hung) hangAction.tryEmit(true)
    }

    /** The UI calls this once it has acted on a Crashed, NeedsSignIn or Failed state. */
    fun consume() {
        when (_state.value) {
            is LaunchState.Crashed,
            is LaunchState.NeedsSignIn,
            is LaunchState.Failed,
            is LaunchState.ChooseAccount,
            is LaunchState.LowMemory -> _state.value = LaunchState.Idle
            else -> if (!busy) _state.value = LaunchState.Idle
        }
    }

    private suspend fun run(instanceId: String, accountId: String?, quickPlay: QuickPlay?, acceptLowMemory: Boolean) {
        val owner = job
        val stored = instances.get(instanceId) ?: run {
            _state.value = LaunchState.Failed(instanceId, FailReason.NO_INSTANCE)
            return
        }
        _state.value = LaunchState.Working(stored.id, stored.name, LaunchStep.CHECKING_ACCOUNT)
        // A one-off Launch as wins over the instance's Play as, which wins over the default account. With neither, Play
        // asks among the accounts the Launch as menu lists.
        val all = accounts.accounts.first()
        val chosen = accountId ?: stored.settings.playingAccountId(all, accounts.active.value?.id) ?: run {
            val unlocked = accounts.offlineUnlocked.first()
            val listed = all.filter { !it.isOffline || unlocked }
            _state.value = if (listed.isEmpty()) LaunchState.NeedsSignIn(stored.id) else LaunchState.ChooseAccount(stored.id, stored.name, listed, quickPlay)
            return
        }
        val account = try {
            accounts.fresh(chosen)
        } catch (e: AuthError) {
            _state.value = when (e) {
                is AuthError.SignInNeeded -> LaunchState.NeedsSignIn(stored.id, all.firstOrNull { it.id == chosen }?.username)
                is AuthError.NotConfigured -> LaunchState.NeedsSignIn(stored.id)
                else -> LaunchState.Failed(stored.id, FailReason.ACCOUNT_CHECK_FAILED, e.message)
            }
            return
        }
        val instance = try {
            preparer.prepare(stored)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = LaunchState.Failed(stored.id, FailReason.PREPARE_FAILED, (e as? InstallException)?.fallbackText)
            return
        }
        if (account.isOffline && !accounts.offlineUnlocked.first()) {
            _state.value = LaunchState.NeedsSignIn(instance.id)
            return
        }
        _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.PICKING_SETTINGS)
        val device = profiler.current()
        val enabledMods = withContext(io) { mods.installed(instance).filter { it.enabled } }
        val modCount = enabledMods.size
        if (!acceptLowMemory) {
            val shortfall = heap?.memoryShortfall(device, instance.minecraftVersion, instance.loader, modCount)
            if (shortfall != null) {
                _state.value = LaunchState.LowMemory(instance.id, instance.name, shortfall, accountId, quickPlay)
                return
            }
        }
        val history = launchHistory.forDevice(device.deviceKey, instance.minecraftVersion, instance.loader)
        val (recommended, fallbacks) = withContext(io) {
            autoSetup.recommend(device, instance, history, modCount, enabledMods) to autoSetup.fallbackChain(device, instance, history, modCount, enabledMods)
        }
        val app = settings.settings.first()
        val defaults = app.launchDefaults
        withContext(io) {
            PlayerDefaultsSync.apply(
                File(paths.instancesDir, instance.id),
                paths.gameDir(instance.id),
                instance.minecraftVersion,
                defaults.toPlayerDefaults(),
            )
        }
        val recordGameTime = app.recordGameTime
        val playerSkin = if (account.isOffline) skins?.offlineSkin(account.id) else null
        val skippedPick = unrunnablePick(instance.settings, instance.minecraftVersion, engine.renderers())
            ?.let { SkippedPick(it, instance.minecraftVersion) }
            ?.also { LauncherLog.w("launch", "${it.renderer} can't run Minecraft ${it.minecraftVersion}, using Auto") }
        val maxHeapMb = heap?.maxHeapMb(device)
        val first = recommended.withOverrides(instance.settings.runnableFor(instance.minecraftVersion, engine.renderers()), defaults, maxHeapMb)
            .withAppSettings(app).copy(playerSkin = playerSkin)
        val chain = listOf(first) + fallbacks
            .map { it.withOverrides(instance.settings.copy(rendererOverride = null, graphicsApiOverride = null), defaults, maxHeapMb).withAppSettings(app).copy(playerSkin = playerSkin) }
            .filter { it.renderer != first.renderer || it.graphicsApi != first.graphicsApi }
            .distinctBy { it.renderer to it.graphicsApi }

        val userPickedRenderer = instance.settings.rendererOverride != null && skippedPick == null
        var crashedRenderer: RendererId? = null
        var attempt = 0
        var rounds = 0
        var turnedOff = 0
        var updatedMods = 0
        var updateRounds = 0
        var heapRaisedMb: Int? = null
        var heapRaises = 0
        val causesFixed = HashSet<Fix>()
        var rendererTriedFor: String? = null
        while (attempt < chain.size) {
            val config = chain[attempt].let { c -> heapRaisedMb?.let { c.copy(heapMb = it) } ?: c }
            val next = chain.getOrNull(attempt + 1)?.renderer
            val started = System.currentTimeMillis()
            var firstFrame = false
            skipToNext = false
            LauncherLog.i("launch", "Starting ${instance.name} (Minecraft ${instance.minecraftVersion}, ${instance.loader.name.lowercase()}) with ${config.renderer}, ${config.heapMb} MB, attempt ${attempt + 1} of ${chain.size}")
            config.reasons.filter { it.code == "renderer_not_supported" || it.code == "renderer_user_vulkan_unsupported" }
                .forEach { LauncherLog.w("launch", it.fallbackText) }
            val toLaunch = withContext(io) { withModJava(instance) }
            val runtime = requestedJavaMajor(toLaunch)?.let { engine.runtimeFor(it)?.majorVersion }
            val session = recorder.start(SessionStart(instance, device, config, withFreshRules(instance, mods.installed(instance).filter { it.enabled }), BuildConfig.VERSION_NAME, runtime, recordGameTime))
            var exit: ExitInfo? = null
            var ended = Ended(false, null)
            var forgeLoadingError = false
            var heapExhausted = false
            var attemptHandle: GameHandle? = null
            try {
                _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.STARTING, config.renderer, crashedRenderer, turnedOff = turnedOff, memoryRaisedMb = heapRaisedMb, skippedPick = skippedPick)
                val h = try {
                    withContext(io) { runningRecord.writeText(instance.id) }
                    engine.launch(withContext(io) { withJoin(toLaunch, quickPlay) }, config, account, session)
                } catch (e: NoMatchingRuntimeException) {
                    exit = ExitInfo(null, null, ExitReason.LAUNCH_FAILED, System.currentTimeMillis(), e.message)
                    _state.value = LaunchState.Failed(instance.id, FailReason.NO_RUNTIME, e.requiredMajor.toString())
                    return
                } catch (e: ProfileMismatchException) {
                    exit = ExitInfo(null, null, ExitReason.LAUNCH_FAILED, System.currentTimeMillis(), e.message)
                    _state.value = LaunchState.Failed(instance.id, FailReason.FILES_OUT_OF_STEP, e.message)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    exit = ExitInfo(null, null, ExitReason.LAUNCH_FAILED, System.currentTimeMillis(), e.message)
                    _state.value = LaunchState.Failed(instance.id, FailReason.ENGINE_ERROR, e.message)
                    return
                }
                attemptHandle = h
                handle = h
                ImageMemory.clear()
                instances.edit(instance.id) { it.copy(lastPlayedEpochMs = started) }
                _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.WAITING_FOR_PICTURE, config.renderer, crashedRenderer, turnedOff = turnedOff, memoryRaisedMb = heapRaisedMb, skippedPick = skippedPick)
                var crashedAlive = false
                var hungStopped = false
                exit = coroutineScope {
                    // A crash screen mod (Not Enough Crashes) keeps the game running after the crash report is written, and so
                    // does Forge's "Error loading mods" screen. That one is written only when mod loading fails, however late
                    // a big pack gets there, so it is watched for past the loading window.
                    val crashWatch = launch {
                        val log = File(paths.gameDir(instance.id), "logs/latest.log")
                        val crashReport = CrashReportWatch(log, started)
                        val logTail = ForgeLoadingError.TailWatch(log, started - MTIME_SLACK_MS)
                        while (true) {
                            delay(CRASH_POLL_MS)
                            val inWindow = System.currentTimeMillis() - started < LOADING_WINDOW_MS
                            val tail = withContext(io) { logTail.read() }
                            val forge = tail.forgeError
                            val full = !forge && heapRaises < MAX_HEAP_RAISES && tail.heapExhausted
                            if (forge || full || inWindow && withContext(io) { crashReport.found() }) {
                                forgeLoadingError = forge
                                heapExhausted = full
                                Log.w(TAG, "stopping the game: ${if (full) "heap exhausted" else if (forge) "forge loading error" else "crash report"}")
                                delay(CRASH_GRACE_MS)
                                crashedAlive = true
                                h.stop()
                                return@launch
                            }
                        }
                    }
                    val hangWatch = launch {
                        val detector = HangDetector(hangLoadingQuietMs, hangFrozenMs, LOADING_WINDOW_MS)
                        val log = File(paths.gameDir(instance.id), "logs/latest.log")
                        val probe = HangProbe.Watcher(log, session.dir)
                        var stamp = -1L
                        var titleReached = false
                        while (true) {
                            delay(hangPollMs)
                            if (_state.value is LaunchState.NoPicture || _state.value is LaunchState.Hung) continue
                            val read = withContext(io) { probe.read(!titleReached) }
                            titleReached = titleReached || read.titleReached
                            val grew = read.stamp != stamp
                            stamp = read.stamp
                            val kind = detector.tick(HangDetector.Tick(hangPollMs, grew, session.live.value.fps > 0f, firstFrame, titleReached, read.visible))
                            if (kind != null) {
                                val before = _state.value
                                _state.value = LaunchState.Hung(instance.id, instance.name, kind)
                                Log.w(TAG, "game looks hung: $kind")
                                if (hangAction.first()) {
                                    hungStopped = true
                                    runCatching { h.dumpThreads() }
                                    h.stopHung()
                                    return@launch
                                }
                                detector.keepWaiting()
                                _state.value = if (!firstFrame) before else LaunchState.Playing(instance.id, instance.name, turnedOff, heapRaisedMb)
                            }
                        }
                    }
                    val watchdog = launch {
                        keepWaiting.onStart { emit(Unit) }.collectLatest {
                            delay(firstFrameTimeoutMs)
                            if (!firstFrame) _state.value = LaunchState.NoPicture(instance.id, instance.name, config.renderer, next)
                        }
                    }
                    val end = h.state.first { s ->
                        if (s is GameState.Running && s.firstFrameAtNanos != null && !firstFrame) {
                            firstFrame = true
                            watchdog.cancel()
                            val wasHung = _state.value is LaunchState.Hung
                            _state.value = LaunchState.Playing(instance.id, instance.name, turnedOff, heapRaisedMb)
                            // The hang watch still waits on the prompt's answer and would watch nothing more until it gets one.
                            if (wasHung) hangAction.tryEmit(false)
                        }
                        s is GameState.Exited
                    } as GameState.Exited
                    watchdog.cancel()
                    crashWatch.cancel()
                    hangWatch.cancel()
                    when {
                        hungStopped -> end.exit.copy(reason = ExitReason.HUNG)
                        skipToNext -> end.exit.copy(reason = ExitReason.NO_FIRST_FRAME)
                        crashedAlive -> end.exit.copy(reason = ExitReason.JAVA_CRASH)
                        else -> end.exit
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    val final = exit ?: ExitInfo(null, null, ExitReason.USER_STOPPED, System.currentTimeMillis()).also { attemptHandle?.stop() }
                    ended = finish(session, final, config, instance, device.deviceKey, firstFrame, started, rendererTriedFor, recordGameTime)
                    // A cancelled launch can still be ending here after Play started the next one, whose game and record these are.
                    if (handle === attemptHandle) handle = null
                    if (job === owner) withContext(io) { runningRecord.delete() }
                }
            }
            currentCoroutineContext().ensureActive()
            val reason = exit!!.reason
            val rendererFault = ended.rendererFault
            val diagnosis = ended.diagnosis
            val ranFor = (System.currentTimeMillis() - started) / 1000
            if (reason in CRASHES) LauncherLog.w("launch", "${instance.name} ended: $reason after $ranFor s") else LauncherLog.i("launch", "${instance.name} ended: $reason after $ranFor s")
            diagnosis?.let { d ->
                LauncherLog.i("doctor", "Result ${d.signatureId} (${d.cause}): ${d.culprits.size} culprit(s)${d.culprits.takeIf { it.isNotEmpty() }?.joinToString(prefix = " [", postfix = "]") { it.fileName }.orEmpty()}, ${d.needs.size} missing need(s), ${d.fixes.size} fix(es)")
            }
            val loadingFault = diagnosis?.duringLoading == true && (forgeLoadingError || System.currentTimeMillis() - started < LOADING_WINDOW_MS)
            val modCrash = diagnosis != null && (reason in MOD_CRASHES || exit.unexplainedKill()) && (!firstFrame || loadingFault || reason == ExitReason.HUNG) && instance.settings.turnOffCrashingMods
            // A crash that may be the renderer's disables mods only once it repeated on the next renderer of this chain.
            val rendererFirst = diagnosis?.rendererFirst == true
            val switched = rendererFirst && rendererTriedFor == diagnosis!!.signatureId
            val unmet = if (modCrash && diagnosis!!.needs.isNotEmpty() && rounds < MAX_TURN_OFF_ROUNDS) unobtainableNeeds(instance, diagnosis) else emptyList()
            // A full heap is the likelier cause of a stall or an out-of-memory stop, so more memory comes before any mod is turned off.
            val heapFix = diagnosis?.takeIf { it.signatureId in HEAP_SIGNATURES }?.fixes?.filterIsInstance<Fix.SetHeap>()?.firstOrNull()
            // A pack, shader pack or config the log blames has a safe, undoable fix; one that didn't help is not applied again.
            val causeFix = if (modCrash && rounds < MAX_TURN_OFF_ROUNDS) diagnosis!!.causeFix()?.takeIf { it !in causesFixed } else null
            when {
                heapFix != null && heapRaises < MAX_HEAP_RAISES && (!firstFrame || loadingFault || heapExhausted || reason == ExitReason.HUNG) -> {
                    _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.RAISING_MEMORY, config.renderer, null, turnedOff = turnedOff, memoryRaisedMb = heapFix.heapMb)
                    runCatching { instances.edit(instance.id) { it.copy(settings = it.settings.copy(heapMbOverride = heapFix.heapMb)) } }
                    heapRaisedMb = heapFix.heapMb
                    LauncherLog.i("phone-safe", "Raised memory to ${heapFix.heapMb} MB for ${instance.name} after ${diagnosis!!.signatureId}")
                    heapRaises++
                    crashedRenderer = null
                }
                unmet.isNotEmpty() -> {
                    _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.TURNING_OFF_MODS, config.renderer, null, turnedOff = turnedOff)
                    val off = turnOffUnobtainable(instance, unmet, PhoneSafeMode.MAX_PER_PLAY - turnedOff)
                    LauncherLog.i("phone-safe", "Turned off $off mod(s) in ${instance.name} that need mods Modrinth doesn't have: ${unmet.joinToString { it.fileName }}")
                    if (off == 0) {
                        _state.value = LaunchState.Crashed(instance.id, session.dir.path)
                        return
                    }
                    rounds++
                    turnedOff += off
                    crashedRenderer = null
                }
                causeFix != null -> {
                    _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.FIXING_CAUSE, config.renderer, null, turnedOff = turnedOff)
                    val fixed = fixCause(instance, diagnosis!!)
                    LauncherLog.i("phone-safe", "${if (fixed) "Applied" else "Could not apply"} $causeFix in ${instance.name} after ${diagnosis.signatureId}")
                    if (!fixed) {
                        _state.value = LaunchState.Crashed(instance.id, session.dir.path)
                        return
                    }
                    causesFixed += causeFix
                    rounds++
                    crashedRenderer = null
                }
                modCrash && diagnosis!!.modCulprits().isNotEmpty() && (!rendererFirst || switched) && rounds < MAX_TURN_OFF_ROUNDS -> {
                    // A newer build of the culprit comes before turning it off; a build that fails again is turned off next round.
                    val updated = if (updateRounds < MAX_UPDATE_ROUNDS && updatedMods < PhoneSafeMode.MAX_PER_PLAY) {
                        _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.UPDATING_MODS, config.renderer, null, turnedOff = turnedOff)
                        updateBeforeOff(instance, diagnosis, PhoneSafeMode.MAX_PER_PLAY - updatedMods)
                    } else {
                        0
                    }
                    if (updated > 0) {
                        LauncherLog.i("phone-safe", "Updated $updated mod(s) in ${instance.name} before turning anything off")
                        updateRounds++
                        updatedMods += updated
                    } else {
                        _state.value = LaunchState.Working(instance.id, instance.name, LaunchStep.TURNING_OFF_MODS, config.renderer, null, turnedOff = turnedOff)
                        val off = turnOff(instance, diagnosis, PhoneSafeMode.MAX_PER_PLAY - turnedOff)
                        LauncherLog.i("phone-safe", "Turned off $off mod(s) in ${instance.name}: ${diagnosis.modCulprits().joinToString { it.fileName }}")
                        if (off == 0) {
                            _state.value = LaunchState.Crashed(instance.id, session.dir.path)
                            return
                        }
                        rounds++
                        turnedOff += off
                    }
                    crashedRenderer = null
                }
                modCrash && rendererFirst && !switched && next != null && !userPickedRenderer -> {
                    rendererTriedFor = diagnosis!!.signatureId
                    crashedRenderer = config.renderer
                    LauncherLog.i("phone-safe", "Trying the next graphics mode for ${instance.name}: ${config.renderer} may be the cause of ${diagnosis.signatureId}")
                    attempt++
                }
                next != null && reason == ExitReason.NO_FIRST_FRAME -> {
                    crashedRenderer = null
                    LauncherLog.i("phone-safe", "No picture from ${config.renderer} for ${instance.name}; trying $next")
                    attempt++
                }
                next != null && rendererFault && !firstFrame && !userPickedRenderer -> {
                    crashedRenderer = config.renderer
                    LauncherLog.i("phone-safe", "${config.renderer} failed for ${instance.name}; trying $next")
                    attempt++
                }
                reason in CRASHES -> {
                    if (modCrash) suggest(instance, diagnosis!!)
                    _state.value = LaunchState.Crashed(instance.id, session.dir.path)
                    return
                }
                else -> {
                    _state.value = LaunchState.Idle
                    return
                }
            }
        }
        _state.value = LaunchState.Idle
    }

    /** 26.x resets the graphics choice on its first launch of an instance; put back what the Game tab wrote, once. */
    private suspend fun reapplyGraphics(instance: Instance) {
        runCatching {
            val current = instances.get(instance.id) ?: return
            val pending = current.settings.graphicsReapply ?: return
            val ran = withContext(io) {
                val graphics = Graphics.entries.firstOrNull { it.name == pending } ?: return@withContext true
                GameOptionsFile(paths.gameDir(instance.id)).reapplyGraphicsAfterFirstLaunch(graphics, current.minecraftVersion)
            }
            if (ran) instances.edit(instance.id) { it.copy(settings = it.settings.copy(graphicsReapply = null)) }
        }
    }

    internal class CrashReportWatch(
        private val log: File,
        private val since: Long,
        chunkSize: Int = IncrementalLogReader.DEFAULT_CHUNK_SIZE,
    ) {
        private val reader = IncrementalLogReader(log, chunkSize)
        private var matched = false

        internal val bytesRead: Long get() = reader.totalBytesRead

        fun found(): Boolean {
            if (!log.isFile || log.lastModified() < since - MTIME_SLACK_MS) {
                matched = false
                reader.reset()
                return false
            }
            runCatching {
                if (matched) {
                    reader.checkTruncationOrSkip { matched = false }
                    if (matched) return true
                }
                reader.read(
                    onReset = { matched = false },
                    onPartialLine = { if ("Crash report saved to" in it) matched = true },
                ) { line ->
                    if ("Crash report saved to" in line) matched = true
                }
            }
            return matched
        }
    }

    private suspend fun withFreshRules(instance: Instance, installed: List<InstalledMod>): List<InstalledMod> {
        val fresh = freshVerdicts ?: return installed
        return try {
            fresh.apply(instance, installed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            installed
        }
    }

    /**
     * The instance with the lowest bundled Java that every turned-on mod accepts, nested jars included. A runtime the player
     * picked is left alone.
     */
    private suspend fun withModJava(instance: Instance): Instance {
        val pick = modJava ?: return instance
        return try {
            pick.raisedFor(engine, instance, mods.installed(instance))?.let { instance.copy(javaMajorVersion = it.major) } ?: instance
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            instance
        }
    }

    /** A Join on launch world deleted since it was picked is dropped, so the game opens on its title screen. */
    private fun withJoin(instance: Instance, quickPlay: QuickPlay?): Instance {
        val target = quickPlay ?: instance.settings.joinOnLaunch
        val kept = target.takeUnless { it is QuickPlay.World && !worldExists(instance.id, it) }
        return if (kept == instance.settings.joinOnLaunch) instance else instance.copy(settings = instance.settings.copy(joinOnLaunch = kept))
    }

    private fun worldExists(instanceId: String, world: QuickPlay.World) = File(WorldStore(paths.gameDir(instanceId)).savesDir, world.folder).isDirectory

    /** Neither the game nor Android said why the process ended; the log may know. */
    private fun ExitInfo.unexplainedKill() = reason == ExitReason.KILLED_BY_SYSTEM && noReason

    /** How an attempt ended: whether the renderer is to blame, and the crash doctor's reading of a crash. */
    private class Ended(val rendererFault: Boolean, val diagnosis: Diagnosis?)

    /**
     * Closes the session and records the outcome. A crash the log pins on mods is not the renderer's fault, unless
     * the crash doctor says to try the next renderer first and [rendererTried] is not that crash already.
     */
    private suspend fun finish(
        session: DiagnosticsSession,
        exit: ExitInfo,
        config: LaunchConfig,
        instance: Instance,
        deviceKey: String,
        firstFrame: Boolean,
        started: Long,
        rendererTried: String?,
        recordGameTime: Boolean,
    ): Ended {
        session.close(exit)
        if (exit.reason == ExitReason.NORMAL || exit.reason == ExitReason.USER_STOPPED) reapplyGraphics(instance)
        runCatching { instances.addPlayTime(instance.id, session.dir.name, if (recordGameTime) playTimeMs(started, exit.endedAtEpochMs, firstFrame) else 0) }
        val diagnosis = if (exit.reason in MOD_CRASHES || exit.unexplainedKill()) diagnose(session) else null
        val modFault = diagnosis?.modCulprits().orEmpty().isNotEmpty() && (!diagnosis!!.rendererFirst || rendererTried == diagnosis.signatureId)
        val rendererFault = when (exit.reason) {
            ExitReason.NATIVE_CRASH -> !modFault
            ExitReason.JAVA_CRASH -> !modFault && !firstFrame && (diagnosis?.rendererFirst == true || diagnosis?.fixes.orEmpty().any { it is Fix.SwitchRenderer })
            else -> false
        }
        launchHistory.record(
            LaunchOutcome(
                deviceKey = deviceKey,
                minecraftVersion = instance.minecraftVersion,
                loader = instance.loader,
                renderer = config.renderer,
                graphicsApi = config.graphicsApi,
                firstFrameReached = firstFrame,
                minutesPlayed = (exit.endedAtEpochMs - started) / 60_000.0,
                crashed = exit.reason in CRASHES,
                atEpochMs = exit.endedAtEpochMs,
                rendererFault = rendererFault,
                driverEnv = config.driverEnv.isNotEmpty(),
            ),
        )
        val historyStore = compatHistory
        if (historyStore != null && firstFrame &&
            (exit.reason == ExitReason.NORMAL || exit.reason == ExitReason.USER_STOPPED) &&
            exit.endedAtEpochMs - started >= WORKED_MIN_MS
        ) {
            runCatching {
                val enabledMods = withContext(io) { mods.installed(instance).filter { it.enabled } }
                for (mod in enabledMods) {
                    historyStore.record(
                        ModOutcome(
                            deviceKey = deviceKey,
                            modKey = mod.modKey,
                            modVersion = mod.metadata?.version,
                            minecraftVersion = instance.minecraftVersion,
                            loader = instance.loader,
                            renderer = config.renderer,
                            graphicsApi = config.graphicsApi,
                            result = ModResult.WORKED,
                            atEpochMs = exit.endedAtEpochMs,
                        ),
                    )
                }
            }
        }
        return Ended(rendererFault, diagnosis)
    }

    /** How many mods phone-safe mode replaced with a newer build; a failure there counts as none, so the culprit is turned off instead. */
    private suspend fun updateBeforeOff(instance: Instance, diagnosis: Diagnosis, budget: Int): Int = try {
        phoneSafe.get().updateBeforeOff(instances.get(instance.id) ?: instance, diagnosis, budget).size
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        0
    }

    /** How many mods phone-safe mode disabled; a failure there counts as none, so the crash screen shows. */
    private suspend fun turnOff(instance: Instance, diagnosis: Diagnosis, budget: Int): Int = try {
        phoneSafe.get().turnOff(instances.get(instance.id) ?: instance, diagnosis, budget).off.size
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        0
    }

    /** The mods the loader said need a mod that isn't installed, when Modrinth has no build of that mod either. */
    private suspend fun unobtainableNeeds(instance: Instance, diagnosis: Diagnosis): List<PhoneSafeMode.Unmet> {
        val lookup = unobtainable ?: return emptyList()
        return try {
            val gone = lookup.of(instances.get(instance.id) ?: instance, diagnosis.needs.map { it.missing })
            diagnosis.needs.filter { it.missing in gone }.map { PhoneSafeMode.Unmet(it.fileName, it.missing) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private suspend fun turnOffUnobtainable(instance: Instance, unmet: List<PhoneSafeMode.Unmet>, budget: Int): Int = try {
        phoneSafe.get().turnOffUnobtainable(instances.get(instance.id) ?: instance, unmet, seen = false, budget = budget).off.size
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        0
    }

    /** False when phone-safe mode could not apply the diagnosis's cause fix, so the crash screen shows. */
    private suspend fun fixCause(instance: Instance, diagnosis: Diagnosis): Boolean = try {
        phoneSafe.get().fixCause(instances.get(instance.id) ?: instance, diagnosis) != null
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        false
    }

    private suspend fun suggest(instance: Instance, diagnosis: Diagnosis) {
        try {
            phoneSafe.get().suggest(instances.get(instance.id) ?: instance, diagnosis)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private suspend fun diagnose(session: DiagnosticsSession): Diagnosis? = try {
        withContext(io) { crashDoctor.analyze(session.dir) }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    companion object {
        const val FIRST_FRAME_TIMEOUT_MS = 60_000L
        private const val RUNNING_GAME_FILE = "running-game"

        private const val TAG = "LaunchController"
        const val MAX_TURN_OFF_ROUNDS = 5
        const val MAX_HEAP_RAISES = 2
        /** Launches that follow an update of the mod a crash blamed; an update the game still crashes on is turned off. */
        const val MAX_UPDATE_ROUNDS = 3
        private val HEAP_SIGNATURES = setOf("game_hung_heap_full", "out_of_memory_heap")
        /** A mod that fails the loading phase does so within this long; a crash later is play's, not the pack's. */
        const val LOADING_WINDOW_MS = 10 * 60_000L
        const val CRASH_POLL_MS = 3_000L
        const val CRASH_GRACE_MS = 5_000L
        const val MTIME_SLACK_MS = 1_000L
        const val HANG_POLL_MS = 5_000L
        const val HANG_LOADING_QUIET_MS = 5 * 60_000L
        const val HANG_FROZEN_MS = 90_000L
        const val WORKED_MIN_MS = 15_000L
        val MOD_CRASHES = setOf(ExitReason.JAVA_CRASH, ExitReason.NATIVE_CRASH, ExitReason.HUNG)
        val CRASHES = setOf(ExitReason.JAVA_CRASH, ExitReason.NATIVE_CRASH, ExitReason.KILLED_BY_SYSTEM, ExitReason.LAUNCH_FAILED, ExitReason.HUNG)
    }
}
