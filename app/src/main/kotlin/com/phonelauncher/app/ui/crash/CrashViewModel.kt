package com.phonelauncher.app.ui.crash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.displayName
import com.phonelauncher.app.domain.namesByFile
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.ui.logs.LogFiles
import com.phonelauncher.app.ui.logs.LogUploadFlow
import com.phonelauncher.app.ui.logs.LogUploader
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.SessionStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface CrashEvent {
    data class Applied(val record: FixRecord) : CrashEvent
    data class Undone(val fix: Fix, val notRestored: List<String>) : CrashEvent
    data object FixFailed : CrashEvent
    data class Busy(val gameRunning: Boolean) : CrashEvent
    data class ShareReady(val file: File) : CrashEvent
    data object ShareFailed : CrashEvent
    data object Played : CrashEvent
}

data class CrashUiState(
    val loading: Boolean = true,
    val error: Boolean = false,
    val instanceName: String? = null,
    val diagnosis: Diagnosis? = null,
    val modNames: Map<String, String> = emptyMap(),
    /** Project titles of the mods the fixes would install, by project id. */
    val installTitles: Map<String, String> = emptyMap(),
    val applied: Map<Fix, FixRecord> = emptyMap(),
    val busyFix: Fix? = null,
    val sharing: Boolean = false,
) {
    fun installName(fix: Fix.InstallMod): String = installTitles[fix.projectId] ?: fix.name
}

@HiltViewModel(assistedFactory = CrashViewModel.Factory::class)
class CrashViewModel @AssistedInject constructor(
    @Assisted("instanceId") val instanceId: String,
    @Assisted("sessionDir") val sessionDir: String,
    private val doctor: CrashDoctor,
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val applier: FixApplier,
    private val history: FixHistory,
    private val sessions: SessionStore,
    private val launcher: LaunchController,
    private val modIndex: ModIndex,
    private val sources: ModSources,
    private val edits: ContentEdits,
    uploader: LogUploader,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("instanceId") instanceId: String, @Assisted("sessionDir") sessionDir: String): CrashViewModel
    }

    private val _state = MutableStateFlow(CrashUiState())
    val state: StateFlow<CrashUiState> = _state.asStateFlow()
    private val _events = Channel<CrashEvent>(Channel.BUFFERED)
    val events: Flow<CrashEvent> = _events.receiveAsFlow()
    private val origin = "crash:${File(sessionDir).name}"

    /** Uploads the game's output of this session, the same text the Minecraft log page shows for it. */
    private val export = uploader.export

    val upload = LogUploadFlow(viewModelScope, uploader) {
        withContext(Dispatchers.IO) { LogFiles.read(File(sessionDir, SessionFiles.GAME_OUTPUT)).map { it.text } }
    }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = false) }
            try {
                val instance = instances.get(instanceId)
                val installed = instance?.let { mods.installed(it) }.orEmpty()
                val names = installed.associate { m -> m.fileName to m.displayName() }
                val d = doctor.analyze(File(sessionDir))
                val applied = history.forInstance(instanceId)
                    .filter { it.origin == origin && it.undoneAtEpochMs == null && it.fix in d.fixes }
                    .associateBy { it.fix }
                _state.update { it.copy(loading = false, instanceName = instance?.name, diagnosis = d, modNames = names, applied = applied) }
                coroutineScope {
                    launch {
                        if (instance != null && installed.any { it.metadata?.projectTitle == null }) {
                            val jarNames = try {
                                modIndex.namesByFile(instance)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyMap()
                            }
                            if (jarNames.isNotEmpty()) {
                                _state.update { s -> s.copy(modNames = installed.associate { m -> m.fileName to m.displayName(jarNames) }) }
                            }
                        }
                    }
                    launch {
                        val titles = d.fixes.filterIsInstance<Fix.InstallMod>().distinctBy { it.projectId }
                            .map { fix -> async { titleOf(fix)?.let { fix.projectId to it } } }.awaitAll().filterNotNull().toMap()
                        if (titles.isNotEmpty()) _state.update { it.copy(installTitles = titles) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = true) }
            }
        }
    }

    private suspend fun titleOf(fix: Fix.InstallMod): String? = try {
        sources.of(fix.source).takeIf { it.source == fix.source }?.project(fix.projectId)?.title
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun apply(fix: Fix) {
        if (_state.value.busyFix != null || fix in _state.value.applied) return
        viewModelScope.launch {
            applyNow(fix)?.let { _events.send(CrashEvent.Applied(it)) }
        }
    }

    /** Applies [fix] if it isn't applied yet, then starts the game; sends [CrashEvent.Played] once it has. */
    private var playing: Job? = null

    fun playWith(fix: Fix) {
        if (_state.value.busyFix != null || playing?.isActive == true) return
        playing = viewModelScope.launch {
            if (fix !in _state.value.applied && applyNow(fix) == null) return@launch
            playAgain()
            _events.send(CrashEvent.Played)
        }
    }

    private suspend fun applyNow(fix: Fix): FixRecord? {
        _state.update { it.copy(busyFix = fix) }
        return try {
            val instance = instances.get(instanceId) ?: error("No instance")
            val record = edits.edit(instanceId) { applier.apply(instance, fix, origin = origin) }
            history.save(record)
            _state.update { it.copy(busyFix = null, applied = it.applied + (fix to record)) }
            record
        } catch (e: CancellationException) {
            throw e
        } catch (e: InstanceBusyException) {
            _state.update { it.copy(busyFix = null) }
            _events.send(CrashEvent.Busy(e.gameRunning))
            null
        } catch (e: Exception) {
            _state.update { it.copy(busyFix = null) }
            _events.send(CrashEvent.FixFailed)
            null
        }
    }

    fun undo(record: FixRecord) {
        if (_state.value.busyFix != null || _state.value.applied[record.fix]?.id != record.id) return
        _state.update { it.copy(busyFix = record.fix) }
        viewModelScope.launch {
            try {
                val result = edits.edit(instanceId) { applier.undo(record) }
                history.markUndone(record.id, System.currentTimeMillis())
                _state.update { it.copy(busyFix = null, applied = it.applied - record.fix) }
                _events.send(CrashEvent.Undone(record.fix, result.skipped))
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _state.update { it.copy(busyFix = null) }
                _events.send(CrashEvent.Busy(e.gameRunning))
            } catch (e: Exception) {
                _state.update { it.copy(busyFix = null) }
                _events.send(CrashEvent.FixFailed)
            }
        }
    }

    fun share() {
        if (_state.value.sharing) return
        viewModelScope.launch {
            _state.update { it.copy(sharing = true) }
            val event = try {
                CrashEvent.ShareReady(sessions.zipForShare(File(sessionDir), export.sessionRedaction()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashEvent.ShareFailed
            }
            _state.update { it.copy(sharing = false) }
            _events.send(event)
        }
    }

    fun playAgain() = launcher.play(instanceId)
}
