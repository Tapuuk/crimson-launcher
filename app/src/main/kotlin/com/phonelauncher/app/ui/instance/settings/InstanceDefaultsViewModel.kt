package com.phonelauncher.app.ui.instance.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.domain.MIN_SCALE_PERCENT
import com.phonelauncher.autosetup.PerformanceDefaults
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.gameoptions.GamePreset
import com.phonelauncher.engine.gameoptions.RecommendedPreset
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import kotlin.math.roundToInt

data class InstanceDefaultsUi(
    val loading: Boolean = true,
    val defaults: LaunchDefaults = LaunchDefaults(),
    val heapMin: Int = 512,
    val heapMax: Int = 2048,
    /** What a game gets when neither it nor these defaults set the memory. */
    val heapAuto: Int = 1024,
    /** The render scale auto-setup picks for this phone when nothing sets one. */
    val autoScalePercent: Int = 100,
    /** The game preset recommended for this phone. */
    val recommendedPreset: GamePreset = GamePreset.BALANCED,
    /** The phone has a sustained performance mode, so its setting shows. */
    val sustainedSupported: Boolean = false,
    /** What Auto picks for sustained performance on this phone. */
    val autoSustained: Boolean = false,
)

@HiltViewModel
class InstanceDefaultsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val heap: HeapPolicy,
    private val profiler: DeviceProfiler,
    @param:AppScope private val appScope: CoroutineScope,
) : ViewModel() {
    constructor(
        settings: SettingsRepository,
        heap: HeapPolicy,
        profiler: DeviceProfiler,
    ) : this(settings, heap, profiler, CoroutineScope(SupervisorJob()))
    private val _state = MutableStateFlow(InstanceDefaultsUi())
    val state: StateFlow<InstanceDefaultsUi> = _state.asStateFlow()
    private val writes = Mutex()
    private var argsJob: Job? = null
    private var pendingArgs: String? = null

    init {
        viewModelScope.launch {
            val device = profiler.current()
            val min = heap.minHeapMb()
            _state.update {
                it.copy(
                    heapMin = min, heapMax = maxOf(heap.maxHeapMb(device), min), heapAuto = heap.defaultHeapMb(device),
                    autoScalePercent = (PerformanceDefaults.resolutionScale(device) * 100).roundToInt().coerceIn(MIN_SCALE_PERCENT, 100),
                    recommendedPreset = RecommendedPreset.of(device),
                    sustainedSupported = device.sustainedPerformanceSupported,
                    autoSustained = PerformanceDefaults.sustainedPerformance(device),
                )
            }
            settings.settings.collect { s -> _state.update { it.copy(loading = false, defaults = s.launchDefaults) } }
        }
    }

    /** A lower maximum takes the minimum down with it, so the page never shows a minimum the game can't get. */
    fun setMaxHeap(mb: Int?) = change { it.copy(maxHeapMb = mb, minHeapMb = it.minHeapMb?.coerceAtMost(mb ?: _state.value.heapAuto)) }

    fun setMinHeap(mb: Int?) = change { it.copy(minHeapMb = mb?.coerceAtMost(it.maxHeapMb ?: _state.value.heapAuto)) }

    fun setResolutionScale(percent: Int?) = change { it.copy(resolutionScalePercent = percent) }

    fun setSustainedPerformance(on: Boolean?) = change { it.copy(sustainedPerformance = on) }

    fun setDefaultPreset(preset: GamePreset?) = change { it.copy(defaultPreset = preset?.name) }

    fun setDefaultFov(degrees: Int?) = change { it.copy(defaultFov = degrees?.coerceIn(30, 110)) }

    fun setDefaultBrightness(percent: Int?) = change { it.copy(defaultBrightnessPercent = percent?.coerceIn(0, 100)) }

    fun setDefaultGuiScale(scale: Int?) = change { it.copy(defaultGuiScale = scale?.coerceIn(0, 4)) }

    fun setDefaultViewBobbing(on: Boolean?) = change { it.copy(defaultViewBobbing = on) }

    fun setDefaultAutoJump(on: Boolean?) = change { it.copy(defaultAutoJump = on) }

    fun setEnv(env: Map<String, String>) {
        _state.update { it.copy(defaults = it.defaults.copy(env = env)) }
        change { it.copy(env = env) }
    }

    /** Saved once typing pauses. */
    fun setJavaArgs(text: String) {
        pendingArgs = text
        argsJob?.cancel()
        argsJob = viewModelScope.launch {
            delay(ARGS_DEBOUNCE_MS)
            pendingArgs = null
            change { it.copy(jvmArgs = splitArgs(text)) }
        }
    }

    override fun onCleared() {
        val text = pendingArgs ?: return
        pendingArgs = null
        argsJob?.cancel()
        appScope.launch {
            writes.withLock { settings.update { it.copy(launchDefaults = it.launchDefaults.copy(jvmArgs = splitArgs(text))) } }
        }
    }

    private fun change(transform: (LaunchDefaults) -> LaunchDefaults) {
        viewModelScope.launch {
            writes.withLock { settings.update { it.copy(launchDefaults = transform(it.launchDefaults)) } }
        }
    }

    private companion object {
        const val ARGS_DEBOUNCE_MS = 600L
    }
}
