package com.phonelauncher.app.ui.instance.notes

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.rememberTypedText
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.content.worlds.InstanceNotes
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class NotesUiState(
    val loading: Boolean = true,
    val instanceName: String = "",
    val text: String = "",
    val readFailed: Boolean = false,
)

@HiltViewModel(assistedFactory = NotesViewModel.Factory::class)
class NotesViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    paths: LauncherPaths,
    @param:AppScope private val appScope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): NotesViewModel
    }

    private val notes = InstanceNotes(paths.gameDir(instanceId))
    private val writes = Mutex()
    private var pending: Job? = null
    private val _state = MutableStateFlow(NotesUiState())
    val state: StateFlow<NotesUiState> = _state.asStateFlow()
    private val _failed = Channel<Unit>(Channel.CONFLATED)
    val saveFailed: Flow<Unit> = _failed.receiveAsFlow()

    init {
        viewModelScope.launch {
            val name = instances.get(instanceId)?.name.orEmpty()
            val read = withContext(io) { runCatching { notes.read() } }
            _state.update {
                it.copy(
                    loading = false,
                    instanceName = name,
                    text = read.getOrDefault(""),
                    readFailed = read.isFailure,
                )
            }
        }
    }

    /** Saved once typing pauses, and on leaving the page. */
    fun edit(text: String) {
        if (_state.value.readFailed) return
        _state.update { it.copy(text = text) }
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            save(text)
        }
    }

    /** Runs in the app scope so leaving the page mid-typing still saves. */
    fun flush() {
        if (_state.value.loading || _state.value.readFailed || pending?.isActive != true) return
        pending?.cancel()
        val text = _state.value.text
        appScope.launch { save(text) }
    }

    private suspend fun save(text: String) {
        try {
            writes.withLock { withContext(io) { notes.write(text) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _failed.trySend(Unit)
        }
    }

    private companion object {
        const val SAVE_DELAY_MS = 500L
    }
}

@Composable
fun NotesContent(vm: NotesViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val failed = stringResource(R.string.notes_save_failed)
    LaunchedEffect(Unit) { vm.saveFailed.collect { snackbar.showSnackbar(failed) } }
    DisposableEffect(Unit) { onDispose { vm.flush() } }
    PageScaffold(
        title = stringResource(R.string.page_notes),
        subtitle = state.instanceName.ifEmpty { null },
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
            val swap = AppMotion.fadeThrough()
            AnimatedContent(state.loading, transitionSpec = { swap }, label = "notesPhase", modifier = Modifier.fillMaxSize()) { loading ->
                if (loading) {
                    LoadingBox()
                } else {
                    val typed = rememberTypedText(state.text)
                    BrickField(
                        value = typed.text,
                        onValueChange = { typed.type(it); vm.edit(it) },
                        readOnly = state.readFailed,
                        placeholder = stringResource(R.string.notes_hint),
                        singleLine = false,
                        modifier = Modifier.fillMaxSize().padding(start = PageMargin, end = PageMargin, top = Space.xs, bottom = Space.l),
                    )
                }
            }
        }
    }
}
