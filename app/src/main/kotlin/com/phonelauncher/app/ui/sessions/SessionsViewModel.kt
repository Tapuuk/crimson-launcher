package com.phonelauncher.app.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.app.ui.logs.LogExport
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class SessionsUiState(val loading: Boolean = true, val instanceName: String? = null, val sessions: List<SessionSummary> = emptyList())

@HiltViewModel(assistedFactory = SessionsViewModel.Factory::class)
class SessionsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    instances: InstanceRepository,
    store: SessionStore,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): SessionsViewModel
    }

    val state: StateFlow<SessionsUiState> = combine(
        flow { emit(instances.get(instanceId)?.name) },
        store.sessions(instanceId),
    ) { name, list -> SessionsUiState(false, name, list.sortedByDescending { it.startedAtEpochMs }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionsUiState())
}

sealed interface DetailEvent {
    data class ShareReady(val file: File) : DetailEvent
    data object ShareFailed : DetailEvent
}

data class SessionDetailUiState(
    val loading: Boolean = true,
    val error: Boolean = false,
    val summary: SessionSummary? = null,
    val stats: SessionStats? = null,
    val timeline: SessionTimeline? = null,
    val sharing: Boolean = false,
) {
    /** The game drew at most one frame, so there are no frame intervals for FPS numbers. */
    val noFrames: Boolean get() = stats != null && stats.frameCount <= 1L
}

@HiltViewModel(assistedFactory = SessionDetailViewModel.Factory::class)
class SessionDetailViewModel @AssistedInject constructor(
    @Assisted("instanceId") val instanceId: String,
    @Assisted("sessionDir") val sessionDir: String,
    private val store: SessionStore,
    private val export: LogExport,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("instanceId") instanceId: String, @Assisted("sessionDir") sessionDir: String): SessionDetailViewModel
    }

    private val _state = MutableStateFlow(SessionDetailUiState())
    val state: StateFlow<SessionDetailUiState> = _state.asStateFlow()
    private val _events = Channel<DetailEvent>(Channel.BUFFERED)
    val events: Flow<DetailEvent> = _events.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = false) }
            try {
                val dir = File(sessionDir)
                withContext(Dispatchers.Default) {
                    val summary = async { store.sessions(instanceId).first().firstOrNull { it.dirPath == sessionDir } }
                    val stats = async { store.stats(dir) }
                    val timeline = async {
                        val frames = async { store.frames(dir) }
                        val perf = async { store.perf(dir) }
                        val events = async { store.events(dir) }
                        ChartData.build(frames.await(), perf.await(), events.await())
                    }
                    _state.update {
                        it.copy(loading = false, summary = summary.await(), stats = stats.await(), timeline = timeline.await())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = true) }
            }
        }
    }

    fun share() {
        if (_state.value.sharing) return
        viewModelScope.launch {
            _state.update { it.copy(sharing = true) }
            val e = try {
                DetailEvent.ShareReady(store.zipForShare(File(sessionDir), export.sessionRedaction()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DetailEvent.ShareFailed
            }
            _state.update { it.copy(sharing = false) }
            _events.send(e)
        }
    }
}
