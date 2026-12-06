package com.phonelauncher.app.ui.instance.screenshots

import com.phonelauncher.app.share.ShareFiles
import com.phonelauncher.app.ui.instance.pages.FolderRef
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.content.worlds.Screenshot
import com.phonelauncher.content.worlds.ScreenshotNameTakenException
import com.phonelauncher.content.worlds.Screenshots
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ScreenshotsUiState(
    val loading: Boolean = true,
    val instanceName: String = "",
    val shots: List<Screenshot> = emptyList(),
)

sealed interface ScreenshotsEvent {
    data class Deleted(val count: Int) : ScreenshotsEvent
    /** Copies in the share folder, ready for the share sheet. */
    data class ShareReady(val files: List<File>) : ScreenshotsEvent
    data object ShareFailed : ScreenshotsEvent
    data class Renamed(val name: String) : ScreenshotsEvent
    data class NameTaken(val name: String) : ScreenshotsEvent
    data object RenameFailed : ScreenshotsEvent
    /** A copy in the share folder, for the screen to put on the clipboard. */
    data class CopyReady(val file: File) : ScreenshotsEvent
    data object CopyFailed : ScreenshotsEvent
    /** Deleted or moved outside the launcher since the list was read. */
    data class Gone(val name: String) : ScreenshotsEvent
}

@HiltViewModel(assistedFactory = ScreenshotsViewModel.Factory::class)
class ScreenshotsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    paths: LauncherPaths,
    @param:ShareDir private val shareDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ScreenshotsViewModel
    }

    private val shots = Screenshots(paths.gameDir(instanceId))
    val folder = FolderRef(paths.instancesDir, shots.dir)
    private val _state = MutableStateFlow(ScreenshotsUiState())
    val state: StateFlow<ScreenshotsUiState> = _state.asStateFlow()
    private val _events = Channel<ScreenshotsEvent>(Channel.BUFFERED)
    val events: Flow<ScreenshotsEvent> = _events.receiveAsFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                val name = instances.get(instanceId)?.name.orEmpty()
                val list = withContext(io) { shots.list() }
                _state.update { it.copy(loading = false, instanceName = name, shots = list) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(loading = false) }
            }
        }
    }

    /** Called as the viewer shows [shot]: one deleted outside the launcher leaves the list with a message. */
    fun shown(shot: Screenshot) {
        viewModelScope.launch {
            if (withContext(io) { shot.file.isFile }) return@launch
            val list = withContext(io) { shots.list() }
            _state.update { it.copy(shots = list) }
            _events.send(ScreenshotsEvent.Gone(shot.file.nameWithoutExtension))
        }
    }

    fun delete(files: Collection<File>) {
        viewModelScope.launch {
            val count = withContext(io) { shots.delete(files) }
            _state.update { s -> s.copy(shots = s.shots.filterNot { it.file in files && !it.file.exists() }) }
            _events.send(ScreenshotsEvent.Deleted(count))
        }
    }

    fun rename(shot: Screenshot, name: String) {
        viewModelScope.launch {
            val event = try {
                val renamed = withContext(io) { shots.rename(shot.file, name) }
                _state.update { it.copy(shots = withContext(io) { shots.list() }) }
                ScreenshotsEvent.Renamed(renamed.nameWithoutExtension)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ScreenshotNameTakenException) {
                ScreenshotsEvent.NameTaken(e.name)
            } catch (e: Exception) {
                ScreenshotsEvent.RenameFailed
            }
            _events.send(event)
        }
    }

    /** Prism's Copy Image: a copy kept in the share folder until the next one, since the clipboard holds a link to it. */
    fun copyImage(shot: Screenshot) {
        viewModelScope.launch {
            val event = try {
                val copy = withContext(io) {
                    val dir = File(shareDir, "clipboard").apply { deleteRecursively(); mkdirs() }
                    shot.file.copyTo(File(dir, shot.file.name), overwrite = true)
                }
                ScreenshotsEvent.CopyReady(copy)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ScreenshotsEvent.CopyFailed
            }
            _events.send(event)
        }
    }

    fun share(files: Collection<File>) {
        viewModelScope.launch {
            try {
                val copies = withContext(io) {
                    val dir = ShareFiles.newScreenshotsDir(shareDir, System.currentTimeMillis())
                    files.map { it.copyTo(File(dir, it.name), overwrite = true) }
                }
                _events.send(ScreenshotsEvent.ShareReady(copies))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(ScreenshotsEvent.ShareFailed)
            }
        }
    }
}
