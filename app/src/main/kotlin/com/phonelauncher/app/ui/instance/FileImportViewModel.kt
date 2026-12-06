package com.phonelauncher.app.ui.instance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.isControllerMod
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PackKind(val folder: String) { RESOURCE("resourcepacks"), SHADER("shaderpacks") }

data class ImportItem(
    val name: String,
    val file: File?,
    val verdict: CompatVerdict? = null,
    val selected: Boolean = true,
    val failed: Boolean = false,
) {
    val scanning: Boolean get() = verdict == null && !failed
}

data class FileImportUi(
    val items: List<ImportItem> = emptyList(),
    val skippedNotJar: Int = 0,
    val adding: Boolean = false,
) {
    val ready: Boolean get() = items.none { it.scanning } && !adding
    val chosen: List<ImportItem> get() = items.filter { it.selected && !it.failed && it.file != null }
}

sealed interface ImportResult {
    /** [count] of the [of] chosen mods went in. */
    data class Mods(val count: Int, val of: Int = count) : ImportResult
    data class Packs(val kind: PackKind, val count: Int) : ImportResult
    data object Failed : ImportResult
    data class Busy(val gameRunning: Boolean) : ImportResult
}

/** "Add from files": picked jars are copied to the scan cache, deep-scanned, then installed through ModInstaller. */
@HiltViewModel(assistedFactory = FileImportViewModel.Factory::class)
class FileImportViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val files: LocalFiles,
    private val paths: LauncherPaths,
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val installer: ModInstaller,
    private val edits: ContentEdits,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): FileImportViewModel
    }

    private val _review = MutableStateFlow<FileImportUi?>(null)
    val review: StateFlow<FileImportUi?> = _review.asStateFlow()
    private val _result = Channel<ImportResult>(Channel.BUFFERED)
    val result: Flow<ImportResult> = _result.receiveAsFlow()
    private var job: Job? = null

    private val importDir get() = paths.cacheDir.resolve("import").resolve(instanceId)

    fun pickedMods(uris: List<String>) {
        if (uris.isEmpty()) return
        job = viewModelScope.launch {
            val named = withContext(io) { uris.map { it to files.displayName(it) } }
            val jars = named.filter { (_, n) -> n.endsWith(".jar", ignoreCase = true) }
            if (jars.isEmpty()) {
                _review.value = null
                _result.send(ImportResult.Failed)
                return@launch
            }
            _review.value = FileImportUi(items = jars.map { (_, n) -> ImportItem(n, null) }, skippedNotJar = named.size - jars.size)
            val instance = instances.get(instanceId)
            if (instance == null) {
                _review.value = null
                _result.send(ImportResult.Failed)
                return@launch
            }
            val ctx = contexts.forInstance(instance)
            jars.forEachIndexed { i, (uri, name) ->
                val item = try {
                    val file = files.copyInto(uri, importDir)
                    val verdict = compat.deep(file, ctx)
                    ImportItem(name, file, verdict, selected = verdict.level != Level.BROKEN)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ImportItem(name, null, failed = true, selected = false)
                }
                _review.update { r -> r?.copy(items = r.items.toMutableList().also { it[i] = item }) }
            }
        }
    }

    fun toggle(index: Int) = _review.update { r ->
        if (r == null || r.adding) r
        else r.copy(items = r.items.mapIndexed { i, it -> if (i == index && !it.failed) it.copy(selected = !it.selected) else it })
    }

    fun addChosen() {
        val r = _review.value ?: return
        if (r.adding || r.chosen.isEmpty()) return
        _review.update { it?.copy(adding = true) }
        job = viewModelScope.launch {
            try {
                val inst = instances.get(instanceId)
                if (inst == null) {
                    _result.send(ImportResult.Failed)
                    return@launch
                }
                val added = edits.edit(instanceId) {
                    var added = 0
                    var error: Exception? = null
                    r.chosen.forEach { item ->
                        try {
                            val file = item.file!!
                            val meta = ModMetadata(source = ModSource.LOCAL, name = item.name.removeSuffix(".jar"), fileName = item.name, sizeBytes = withContext(io) { file.length() })
                            installer.install(file, meta, inst, item.verdict, enabled = !item.verdict.isControllerMod)
                            added++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e
                        }
                    }
                    if (added == 0) error?.let { throw it }
                    added
                }
                _result.send(ImportResult.Mods(added, r.chosen.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _result.send(ImportResult.Busy(e.gameRunning))
            } catch (e: Exception) {
                _result.send(ImportResult.Failed)
            } finally {
                cleanUp()
                _review.value = null
            }
        }
    }

    fun dismiss() {
        if (_review.value?.adding == true) return
        job?.cancel()
        _review.value = null
        viewModelScope.launch { cleanUp() }
    }

    fun pickedPacks(kind: PackKind, uris: List<String>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            try {
                val dir = paths.gameDir(instanceId).resolve(kind.folder)
                edits.edit(instanceId) { uris.forEach { files.copyInto(it, dir) } }
                _result.send(ImportResult.Packs(kind, uris.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _result.send(ImportResult.Busy(e.gameRunning))
            } catch (e: Exception) {
                _result.send(ImportResult.Failed)
            }
        }
    }

    private suspend fun cleanUp() = withContext(io) { importDir.deleteRecursively() }
}
