package com.phonelauncher.app.ui.instance.game

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.MIN_SCALE_PERCENT
import com.phonelauncher.app.domain.resolutionScalePercent
import com.phonelauncher.app.domain.toPlayerDefaults
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.autosetup.PerformanceDefaults
import com.phonelauncher.core.model.DeviceProfile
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
import com.phonelauncher.engine.gameoptions.PlayerDefaultsSync
import com.phonelauncher.engine.gameoptions.PlayerOption
import com.phonelauncher.engine.gameoptions.PlayerValues
import com.phonelauncher.engine.gameoptions.PresetKey
import com.phonelauncher.engine.gameoptions.PresetSelection
import com.phonelauncher.engine.gameoptions.PresetState
import com.phonelauncher.engine.gameoptions.PresetValues
import com.phonelauncher.engine.gameoptions.RecommendedPreset
import com.phonelauncher.engine.launch.MaxFpsOption
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class GameSettingsUi(
    val loading: Boolean = true,
    /** False for a version the launcher has no options table for. */
    val supported: Boolean = false,
    val version: String = "",
    /** The game is running or an install holds the instance, so nothing here can change. */
    val locked: Boolean = false,
    val preset: PresetState = PresetState.Unset,
    val selection: PresetSelection = PresetSelection.None,
    val recommended: GamePreset = GamePreset.BALANCED,
    val player: PlayerValues? = null,
    /** The preset-owned options as options.txt has them. */
    val settings: PresetValues = PresetValues.VANILLA,
    val available: Set<PresetKey> = emptySet(),
    val fastClouds: Boolean = true,
    /** The launcher's resolution scale for this instance, 25 to 100. */
    val resolutionPercent: Int = 100,
    /** Increments on each disk reload so sliders clear failed pending edits. */
    val revision: Long = 0L,
) {
    /** The options under the presets take edits: Custom is selected and nothing holds the instance. */
    val optionsEditable: Boolean get() = selection.editable && !locked
}

sealed interface GameSettingsEvent {
    data object Edited : GameSettingsEvent
    data class Busy(val gameRunning: Boolean) : GameSettingsEvent
    data object Failed : GameSettingsEvent
}

@HiltViewModel(assistedFactory = GameSettingsViewModel.Factory::class)
class GameSettingsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val launcher: LaunchController,
    private val edits: ContentEdits,
    private val profiler: DeviceProfiler,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val appSettings: SettingsRepository? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): GameSettingsViewModel
    }

    private val file = GameOptionsFile(paths.gameDir(instanceId))
    private val _state = MutableStateFlow(GameSettingsUi())
    val state: StateFlow<GameSettingsUi> = _state.asStateFlow()
    private val _events = Channel<GameSettingsEvent>(Channel.BUFFERED)
    val events: Flow<GameSettingsEvent> = _events.receiveAsFlow()
    private val writes = Mutex()
    private val inFlightWrites = AtomicInteger(0)
    private val revisionCounter = AtomicLong(0L)
    private var shortSide: Int? = null
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch { launcher.state.collect { refreshLock() } }
        viewModelScope.launch {
            instances.instances()
                .map { list -> list.firstOrNull { it.id == instanceId }?.settings }
                .distinctUntilChanged()
                .drop(1)
                .collect { refresh() }
        }
        appSettings?.let { repo ->
            viewModelScope.launch {
                repo.settings
                    .map { it.launchDefaults }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { refresh() }
            }
        }
        refresh()
    }

    /** Reads options.txt and the instance again; called when the tab opens and after anything changes. */
    fun refresh() {
        if (inFlightWrites.get() > 0) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val (instance, device, defaults) = withContext(io) {
                coroutineScope {
                    val instDeferred = async { instances.get(instanceId) }
                    val deviceDeferred = async {
                        runCatching { profiler.current() }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                    }
                    val defaultsDeferred = async {
                        appSettings?.let {
                            runCatching { it.settings.first().launchDefaults }
                                .onFailure { e -> if (e is CancellationException) throw e }
                                .getOrNull()
                        } ?: LaunchDefaults()
                    }
                    Triple(instDeferred.await(), deviceDeferred.await(), defaultsDeferred.await())
                }
            }
            if (instance == null || inFlightWrites.get() > 0) return@launch
            shortSide = device?.screenShortSidePx
            val locked = edits.gameRunning(instanceId) || edits.isHeld(instanceId)
            val next = withContext(io) { read(instance, device, defaults) }
            if (inFlightWrites.get() > 0) return@launch
            _state.value = next.copy(locked = locked, revision = revisionCounter.incrementAndGet())
        }
    }

    private suspend fun refreshLock() {
        val locked = edits.gameRunning(instanceId) || edits.isHeld(instanceId)
        _state.update { if (it.locked == locked) it else it.copy(locked = locked) }
    }

    private fun read(instance: Instance, device: DeviceProfile?, defaults: LaunchDefaults): GameSettingsUi {
        val version = instance.minecraftVersion
        val text = file.text()
        val playerText = PlayerDefaultsSync.preview(text, File(paths.instancesDir, instance.id), version, defaults.toPlayerDefaults())
        val preset = GameOptionsFile.presetState(text, version, instance.settings.resolutionScalePercent, shortSide)
        val autoScale = device?.let { (PerformanceDefaults.resolutionScale(it) * 100).roundToInt().coerceIn(MIN_SCALE_PERCENT, 100) } ?: 100
        return GameSettingsUi(
            loading = false,
            supported = GameVersion(version).known,
            version = version,
            preset = preset,
            selection = PresetSelection.of(preset, instance.settings.gameSettingsCustom),
            recommended = device?.let(RecommendedPreset::of) ?: GamePreset.BALANCED,
            player = GameOptionsFile.player(playerText, version),
            settings = GameOptionsFile.settings(text, version) ?: PresetValues.VANILLA,
            available = GameOptionsFile.available(version),
            fastClouds = GameOptionsFile.hasFastClouds(version),
            resolutionPercent = resolutionScalePercent(instance.settings, defaults, autoScale),
        )
    }

    fun applyPreset(preset: GamePreset) = change { instance ->
        val reset = GameOptionsFile.resetsOnFirstLaunch(instance.minecraftVersion, file.text())
        file.apply(preset, instance.minecraftVersion)
        MaxFpsOption.forget(File(paths.instancesDir, instanceId))
        val percent = preset.resolutionPercent(shortSide)
        instances.edit(instanceId) { it.copy(settings = it.settings.copy(resolutionScalePercent = percent, maxFps = null, gameSettingsCustom = false, graphicsReapply = if (reset) preset.settings.graphics.name else null)) }
    }

    /** Unlocks the options under the presets, starting from what the file holds now. */
    fun pickCustom() = change { instances.edit(instanceId) { it.copy(settings = it.settings.copy(gameSettingsCustom = true)) } }

    /** Changes preset-owned options in options.txt; a new frame limit replaces the launcher's own, which would be applied at launch. */
    fun editSettings(transform: (PresetValues) -> PresetValues) = change { instance ->
        val before = file.settings(instance.minecraftVersion) ?: return@change
        val after = transform(before)
        val reset = after.graphics != before.graphics && GameOptionsFile.resetsOnFirstLaunch(instance.minecraftVersion, file.text())
        file.change(instance.minecraftVersion) { after }
        if (after.maxFps != before.maxFps) MaxFpsOption.forget(File(paths.instancesDir, instanceId))
        instances.edit(instanceId) {
            it.copy(
                settings = it.settings.copy(
                    gameSettingsCustom = true,
                    maxFps = if (after.maxFps != before.maxFps) null else it.settings.maxFps,
                    graphicsReapply = if (reset) after.graphics.name else it.settings.graphicsReapply,
                ),
            )
        }
    }

    fun setResolution(percent: Int) = change {
        instances.edit(instanceId) { it.copy(settings = it.settings.copy(resolutionScalePercent = percent, gameSettingsCustom = true)) }
    }

    fun setFov(degrees: Int) = change { instance ->
        file.setFov(degrees)
        PlayerDefaultsSync.markOverridden(File(paths.instancesDir, instanceId), PlayerOption.FOV, instance.minecraftVersion)
    }

    fun setFraction(option: PlayerOption, value: Double) = change { instance ->
        file.setFraction(option, value, instance.minecraftVersion)
        PlayerDefaultsSync.markOverridden(File(paths.instancesDir, instanceId), option, instance.minecraftVersion)
    }

    fun setGuiScale(scale: Int) = change { instance ->
        file.setGuiScale(scale)
        PlayerDefaultsSync.markOverridden(File(paths.instancesDir, instanceId), PlayerOption.GUI_SCALE, instance.minecraftVersion)
    }

    fun setFlag(option: PlayerOption, on: Boolean) = change { instance ->
        file.setFlag(option, on, instance.minecraftVersion)
        PlayerDefaultsSync.markOverridden(File(paths.instancesDir, instanceId), option, instance.minecraftVersion)
    }

    /** Queues each change behind prior edits and takes the instance lock at once so Play waits for it. */
    private fun change(write: suspend (Instance) -> Unit) {
        refreshJob?.cancel()
        inFlightWrites.incrementAndGet()
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    writes.withLock {
                        edits.edit(instanceId) {
                            withContext(io) {
                                val instance = instances.get(instanceId) ?: return@withContext
                                write(instance)
                            }
                        }
                        _events.send(GameSettingsEvent.Edited)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _events.send(GameSettingsEvent.Busy(e.gameRunning))
            } catch (e: Exception) {
                _events.send(GameSettingsEvent.Failed)
            } finally {
                if (inFlightWrites.decrementAndGet() == 0) refresh()
            }
        }
    }
}
