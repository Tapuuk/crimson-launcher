package com.phonelauncher.app.ui.browse

import com.phonelauncher.app.domain.ProgressThrottle
import com.phonelauncher.app.domain.finished
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.incoming.ExternalIntentActivity
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.NoSpaceLeftException
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ModpackUi(
    val loading: Boolean = true,
    val error: Boolean = false,
    val project: ModProject? = null,
    val versions: List<ModMetadata> = emptyList(),
    /** The version being downloaded. */
    val downloading: String? = null,
    val doneBytes: Long = 0,
    val totalBytes: Long? = null,
    val downloadFailed: Boolean = false,
    val tooLarge: Boolean = false,
    /** Bytes needed and bytes free, when the pack doesn't fit. */
    val noSpace: Pair<Long, Long>? = null,
)

/** A modpack's page: its versions, and downloading one into the incoming folder for the import review. */
@HiltViewModel(assistedFactory = ModpackViewModel.Factory::class)
class ModpackViewModel @AssistedInject constructor(
    @Assisted("project") val projectId: String,
    @Assisted source: ModSource,
    sources: ModSources,
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("project") projectId: String, source: ModSource): ModpackViewModel
    }

    private val repo = sources.of(source)
    private val _state = MutableStateFlow(ModpackUi())
    val state: StateFlow<ModpackUi> = _state.asStateFlow()
    private val _ready = Channel<String>(Channel.BUFFERED)
    /** The downloaded pack's path, inside the incoming folder the import screen accepts. */
    val ready: Flow<String> = _ready.receiveAsFlow()
    private var job: Job? = null
    internal var freeBytes: (File) -> Long = { it.usableSpace }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = false) }
            try {
                val project = repo.project(projectId)
                val versions = repo.modpackVersions(projectId)
                _state.update { it.copy(loading = false, project = project, versions = versions) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = true) }
            }
        }
    }

    fun install(versionId: String) {
        val meta = _state.value.versions.firstOrNull { it.versionId == versionId } ?: return
        val url = meta.downloadUrl ?: return
        val assembled = repo.assemblesPacks
        if (!assembled && meta.sha1 == null && meta.sha512 == null) {
            _state.update { it.copy(downloadFailed = true) }
            return
        }
        val prev = job
        job = viewModelScope.launch {
            prev?.cancelAndJoin()
            _state.update { it.copy(downloading = versionId, doneBytes = 0, totalBytes = meta.sizeBytes, downloadFailed = false, tooLarge = false, noSpace = null) }
            val size = meta.sizeBytes
            if (size != null && size > ExternalIntentActivity.MODPACK_LIMIT) {
                _state.update { it.copy(downloading = null, tooLarge = true) }
                return@launch
            }
            // Named by the pack's hash, or its site, pack and version, so a download cut short by the app being killed
            // resumes from its .part files.
            val key = if (assembled) {
                "${meta.source}-${meta.projectId}-${meta.versionId}".lowercase().replace(Regex("[^a-z0-9._-]"), "_").take(80)
            } else {
                (meta.sha1 ?: meta.sha512).orEmpty().lowercase().filter { it in '0'..'9' || it in 'a'..'f' }.take(40)
            }
            val dir = File(paths.cacheDir, "incoming/" + if (key.isEmpty()) UUID.randomUUID().toString() else "pack-$key")
            var done = false
            var total = size
            try {
                val free = withContext(io) { freeBytes(dir.apply { mkdirs() }) }
                if (size != null && size > free) {
                    _state.update { it.copy(downloading = null, noSpace = size to free) }
                    return@launch
                }
                val throttle = ProgressThrottle()
                val target = if (assembled) {
                    repo.packFile(meta, dir) { doneBytes, totalBytes ->
                        if (doneBytes > ExternalIntentActivity.MODPACK_LIMIT) throw TooLarge()
                        total = totalBytes ?: total
                        if (totalBytes != null && totalBytes > free) throw NoSpaceLeftException(dir.path)
                        if (throttle.pass(finished(doneBytes, totalBytes ?: size))) _state.update { it.copy(doneBytes = doneBytes, totalBytes = totalBytes ?: size) }
                    }
                } else {
                    val name = (meta.fileName ?: url.substringAfterLast('/').substringBefore('?'))
                        .replace(Regex("[^A-Za-z0-9._+-]"), "_").ifBlank { "pack.zip" }
                    val file = File(dir, name)
                    val request = DownloadRequest(url, file.path, meta.sha1, meta.sha512, size)
                    downloader.downloadAll(listOf(request), parallelism = 1).collect { p ->
                        if (p.doneBytes > ExternalIntentActivity.MODPACK_LIMIT) throw TooLarge()
                        if (throttle.pass(p.doneFiles == p.totalFiles)) _state.update { it.copy(doneBytes = p.doneBytes, totalBytes = p.totalBytes ?: size) }
                    }
                    file
                }
                done = true
                _state.update { it.copy(downloading = null) }
                _ready.send(target.path)
            } catch (e: CancellationException) {
                _state.update { it.copy(downloading = null) }
                throw e
            } catch (e: NoSpaceLeftException) {
                val free = withContext(NonCancellable + io) { freeBytes(dir) }
                _state.update { it.copy(downloading = null, noSpace = (total ?: it.doneBytes) to free) }
            } catch (e: TooLarge) {
                _state.update { it.copy(downloading = null, tooLarge = true) }
            } catch (e: Exception) {
                _state.update { it.copy(downloading = null, downloadFailed = true) }
            } finally {
                if (!done) withContext(NonCancellable + io) { dir.deleteRecursively() }
            }
        }
    }

    private class TooLarge : Exception()

    fun cancel() {
        job?.cancel()
    }
}
