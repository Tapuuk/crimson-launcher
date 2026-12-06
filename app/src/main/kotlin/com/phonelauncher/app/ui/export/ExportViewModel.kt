package com.phonelauncher.app.ui.export

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.content.export.ExportFormat
import com.phonelauncher.content.export.ExportItem
import com.phonelauncher.content.export.ExportOptions
import com.phonelauncher.content.export.ExportResult
import com.phonelauncher.content.export.InstanceExporter
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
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
import com.phonelauncher.app.files.LocalFiles

data class ExportUiState(
    val instance: Instance? = null,
    val loading: Boolean = true,
    val format: ExportFormat = ExportFormat.PRISM,
    val name: String = "",
    val version: String = "1.0.0",
    val summary: String = "",
    val disabledOptional: Boolean = true,
    val items: List<ExportItem> = emptyList(),
    val included: Set<String> = emptySet(),
    /** (done, total) files while an export runs. */
    val progress: Pair<Int, Int>? = null,
    /** True while copying the finished export into the destination the user picked. */
    val saving: Boolean = false,
) {
    val busy: Boolean get() = progress != null || saving
}

sealed interface ExportEvent {
    /** The file is written; [target] says where it goes next. */
    data class Ready(val file: File, val target: Target, val result: ExportResult) : ExportEvent
    data object Failed : ExportEvent
    data object Saved : ExportEvent
    enum class Target { SAVE, SHARE }
}

@HiltViewModel(assistedFactory = ExportViewModel.Factory::class)
class ExportViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    @Assisted val format: ExportFormat,
    private val instances: InstanceRepository,
    private val exporter: InstanceExporter,
    private val managedPacks: ManagedPacks,
    @param:ShareDir private val shareDir: File,
    private val files: LocalFiles,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String, format: ExportFormat): ExportViewModel
    }

    private val _state = MutableStateFlow(ExportUiState(format = format))
    val state: StateFlow<ExportUiState> = _state.asStateFlow()
    private val _events = Channel<ExportEvent>(Channel.BUFFERED)
    val events: Flow<ExportEvent> = _events.receiveAsFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            val instance = instances.get(instanceId)
            val items = instance?.let { exporter.items(it) }.orEmpty()
            val managed = managedPacks.load(instanceId)
            _state.update {
                it.copy(
                    instance = instance,
                    loading = false,
                    name = instance?.name.orEmpty(),
                    version = managed?.version ?: it.version,
                    items = items,
                    included = items.map { i -> i.name }.toSet(),
                )
            }
        }
    }

    fun setName(v: String) = _state.update { it.copy(name = v) }
    fun setVersion(v: String) = _state.update { it.copy(version = v) }
    fun setSummary(v: String) = _state.update { it.copy(summary = v) }
    fun setDisabledOptional(v: Boolean) = _state.update { it.copy(disabledOptional = v) }

    fun toggle(name: String) = _state.update {
        it.copy(included = if (name in it.included) it.included - name else it.included + name)
    }

    fun fileName(s: ExportUiState = _state.value): String {
        val base = s.name.ifBlank { s.instance?.name ?: "instance" }.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifBlank { "instance" }
        return when (s.format) {
            ExportFormat.PRISM -> "$base.zip"
            ExportFormat.MODRINTH -> "$base.mrpack"
        }
    }

    fun export(target: ExportEvent.Target) {
        val s = _state.value
        val instance = s.instance ?: return
        if (job?.isActive == true || s.saving) return
        job = viewModelScope.launch {
            _state.update { it.copy(progress = 0 to 0) }
            try {
                val out = File(shareDir, fileName(s))
                withContext(io) {
                    shareDir.mkdirs()
                    pruneOldExports(shareDir, System.currentTimeMillis())
                }
                val options = ExportOptions(s.format, s.name, s.version, s.summary, s.included, s.disabledOptional)
                val result = exporter.export(instance, options, out) { done, total -> _state.update { it.copy(progress = done to total) } }
                _events.send(ExportEvent.Ready(out, target, result))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(ExportEvent.Failed)
            } finally {
                _state.update { it.copy(progress = null) }
            }
        }
    }

    /** Copies a finished export to where the user picked in the system's "Save to" screen. */
    fun saveTo(file: File, uri: Uri) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                files.writeTo(uri.toString()) { out -> file.inputStream().use { it.copyTo(out) } }
                _events.send(ExportEvent.Saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(ExportEvent.Failed)
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

private val EXPORT_SUFFIXES = listOf(".zip", ".mrpack", ".part")
private const val KEEP_EXPORTS_MS = 10 * 60_000L

/** Deletes earlier exports; ones from the last few minutes stay, since a share target may still be reading them. */
internal fun pruneOldExports(dir: File, now: Long) {
    dir.listFiles { f -> f.isFile && EXPORT_SUFFIXES.any { f.name.endsWith(it) } && now - f.lastModified() > KEEP_EXPORTS_MS }
        .orEmpty()
        .forEach { it.delete() }
}
