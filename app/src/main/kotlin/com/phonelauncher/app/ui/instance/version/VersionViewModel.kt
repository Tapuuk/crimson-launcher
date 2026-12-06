package com.phonelauncher.app.ui.instance.version

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.app.work.GameRunningException
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.ModpackBusyException
import com.phonelauncher.app.work.NotEnoughSpaceException
import com.phonelauncher.app.work.VersionTarget
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.VersionRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VersionUiState(
    val offlineUnlocked: Boolean = false,
    val instance: Instance? = null,
    val missing: Boolean = false,
    val versions: List<String> = emptyList(),
    val loadingVersions: Boolean = true,
    val versionsFailed: Boolean = false,
    val showSnapshots: Boolean = false,
    val showExperiments: Boolean = false,
    /** The version and loader the player picked; equal to the instance's until they change something. */
    val minecraftVersion: String? = null,
    val loader: Loader = Loader.VANILLA,
    /** Always the list for [minecraftVersion] and [loader]; empty while it loads. */
    val loaderVersions: List<String> = emptyList(),
    val loadingLoaderVersions: Boolean = false,
    /** The loader's version list couldn't be fetched and none is known. */
    val loaderError: Boolean = false,
    /** null means the newest. */
    val loaderVersion: String? = null,
    val installing: Boolean = false,
    val progress: InstallProgress? = null,
    val error: VersionError? = null,
) {
    val autoLoaderVersion: String? get() = com.phonelauncher.content.versions.LoaderVersionOrder.preferred(loaderVersions)

    val target: VersionTarget?
        get() {
            val mc = minecraftVersion ?: return null
            val lv = if (loader == Loader.VANILLA) null else loaderVersion ?: autoLoaderVersion
            return VersionTarget(mc, loader, lv)
        }

    /** True when the picked version or loader differs from what is installed. */
    val changed: Boolean
        get() {
            val i = instance ?: return false
            val t = target ?: return false
            return t.minecraftVersion != i.minecraftVersion || t.loader != i.loader ||
                (t.loader != Loader.VANILLA && t.loaderVersion != null && t.loaderVersion != i.loaderVersion)
        }

    val canApply: Boolean get() = changed && !installing && (loader == Loader.VANILLA || loaderVersions.isNotEmpty())
}

sealed interface VersionError {
    data object SignIn : VersionError
    data class NoSpace(val needed: Long, val free: Long) : VersionError
    data object Failed : VersionError
    /** Refused before starting: the game is running or its modpack is updating. */
    data class Busy(val message: String) : VersionError
}

sealed interface VersionEvent {
    /** [javaCleared] is the pinned Java the change dropped because the new version needs a newer one. */
    data class Changed(val javaCleared: Int? = null) : VersionEvent
    data object Repaired : VersionEvent
}

@HiltViewModel(assistedFactory = VersionViewModel.Factory::class)
class VersionViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val versions: VersionRepository,
    private val work: InstallWork,
    private val gate: DownloadGate,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): VersionViewModel
    }

    private val _state = MutableStateFlow(VersionUiState())
    val state: StateFlow<VersionUiState> = _state.asStateFlow()
    private val _events = Channel<VersionEvent>(Channel.BUFFERED)
    val events: Flow<VersionEvent> = _events.receiveAsFlow()

    /** What the running install does, so its end can be reported; null for one this screen didn't see start. */
    private var running: VersionEvent? = null
    private var versionsJob: Job? = null
    private var loaderJob: Job? = null

    init {
        viewModelScope.launch {
            gate.offlineUnlocked.collect { u ->
                _state.update {
                    it.copy(
                        offlineUnlocked = u,
                        error = if (u && it.error == VersionError.SignIn) null else it.error,
                    )
                }
            }
        }
        viewModelScope.launch {
            val instance = instances.get(instanceId)
            if (instance == null) {
                _state.update { it.copy(missing = true, loadingVersions = false) }
                return@launch
            }
            _state.update { it.copy(instance = instance, minecraftVersion = instance.minecraftVersion, loader = instance.loader, loaderVersion = instance.loaderVersion) }
            refreshLoaderVersions()
            loadVersions()
            watch()
        }
    }

    fun loadVersions() {
        versionsJob?.cancel()
        versionsJob = viewModelScope.launch {
            _state.update { it.copy(loadingVersions = true, versionsFailed = false) }
            val snapshots = _state.value.showSnapshots
            val experiments = _state.value.showExperiments
            versions.cachedMinecraftVersions(snapshots, experiments)?.map { it.id }?.takeIf { it.isNotEmpty() }?.let { showVersions(it, loading = true) }
            try {
                showVersions(versions.minecraftVersions(snapshots, experiments).map { it.id }, loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loadingVersions = false, versionsFailed = it.versions.isEmpty()) }
            }
        }
    }

    private fun showVersions(list: List<String>, loading: Boolean) {
        var mcChanged = false
        _state.update { s ->
            val current = s.instance?.minecraftVersion
            val withCurrent = if (current != null && current !in list) listOf(current) + list else list
            val pickedInvalid = !loading && s.minecraftVersion != null && s.minecraftVersion !in withCurrent
            val nextMc = if (pickedInvalid) current ?: withCurrent.firstOrNull() else s.minecraftVersion
            mcChanged = nextMc != s.minecraftVersion
            s.copy(
                loadingVersions = loading,
                versions = withCurrent,
                minecraftVersion = nextMc,
                loaderVersion = if (pickedInvalid) s.instance?.loaderVersion.takeIf { s.loader == s.instance?.loader } else s.loaderVersion,
                loaderVersions = if (mcChanged) emptyList() else s.loaderVersions,
            )
        }
        if (mcChanged) refreshLoaderVersions()
    }

    fun setShowSnapshots(show: Boolean) {
        _state.update { it.copy(showSnapshots = show) }
        loadVersions()
    }

    fun setShowExperiments(show: Boolean) {
        _state.update { it.copy(showExperiments = show) }
        loadVersions()
    }

    fun pickVersion(id: String) = pick { s -> s.copy(minecraftVersion = id, loaderVersion = s.instance?.loaderVersion.takeIf { id == s.instance?.minecraftVersion && s.loader == s.instance.loader }) }

    fun pickLoader(loader: Loader) = pick { s -> s.copy(loader = loader, loaderVersion = s.instance?.loaderVersion.takeIf { loader == s.instance?.loader && s.minecraftVersion == s.instance.minecraftVersion }) }

    fun pickLoaderVersion(v: String?) = _state.update { it.copy(loaderVersion = v) }

    /** Puts the picks back to what is installed. */
    fun reset() {
        val i = _state.value.instance ?: return
        pick { it.copy(minecraftVersion = i.minecraftVersion, loader = i.loader, loaderVersion = i.loaderVersion) }
    }

    /** Drops the loader versions of the previous pick, so Apply can't install one meant for another game version or loader. */
    private fun pick(change: (VersionUiState) -> VersionUiState) {
        _state.update { s ->
            val next = change(s)
            if (next.minecraftVersion != s.minecraftVersion || next.loader != s.loader) next.copy(loaderVersions = emptyList()) else next
        }
        refreshLoaderVersions()
    }

    /** The known list shows at once and the fresh one replaces it; each pick cancels the fetch of the one before. */
    private fun refreshLoaderVersions() {
        loaderJob?.cancel()
        val s = _state.value
        val mc = s.minecraftVersion ?: return
        val loader = s.loader
        loaderJob = viewModelScope.launch {
            _state.update { it.copy(loadingLoaderVersions = true, loaderError = false) }
            val cached = if (loader == Loader.VANILLA) emptyList() else versions.cachedLoaderVersions(loader, mc).orEmpty()
            if (cached.isNotEmpty()) _state.update { if (it.loader == loader && it.minecraftVersion == mc) it.copy(loaderVersions = cached) else it }
            var failed = false
            val list = if (loader == Loader.VANILLA) {
                emptyList()
            } else {
                try {
                    versions.loaderVersions(loader, mc)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = cached.isEmpty()
                    cached
                }
            }
            _state.update {
                if (it.loader == loader && it.minecraftVersion == mc) it.copy(loaderVersions = list, loadingLoaderVersions = false, loaderError = failed) else it
            }
        }
    }

    fun retryLoaderVersions() = refreshLoaderVersions()

    /** Installs the picked version and loader. The instance keeps its old ones until the install succeeds. */
    fun apply() {
        val s = _state.value
        if (!s.canApply) return
        start(VersionEvent.Changed(), s.target)
    }

    /** Checks every library, asset and the game jar by hash and downloads the missing or damaged ones. */
    fun downloadAll() {
        if (_state.value.installing) return
        start(VersionEvent.Repaired, null)
    }

    fun cancel() = work.cancelInstance(instanceId)

    fun clearSignInError() = _state.update { if (it.error == VersionError.SignIn) it.copy(error = null) else it }

    fun dismissError() = _state.update { it.copy(error = null) }

    private fun start(event: VersionEvent, target: VersionTarget?) {
        _state.update { it.copy(installing = true, progress = null, error = null) }
        running = event
        viewModelScope.launch {
            try {
                work.installInstance(instanceId, deleteOnFailure = false, target = target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                running = null
                val error = when (e) {
                    is SignInNeededException -> VersionError.SignIn
                    is NotEnoughSpaceException -> VersionError.NoSpace(e.neededBytes, e.freeBytes)
                    is GameRunningException, is ModpackBusyException -> VersionError.Busy(e.message.orEmpty())
                    else -> VersionError.Failed
                }
                _state.update { it.copy(installing = false, error = error) }
            }
        }
    }

    private suspend fun watch() {
        work.instance(instanceId).collect { status ->
            when (status) {
                is InstallStatus.Running -> {
                    if (running == null) running = VersionEvent.Repaired
                    _state.update { it.copy(installing = true, progress = status.progress ?: it.progress) }
                }
                is InstallStatus.Done -> ended(ok = true)
                is InstallStatus.Failed -> ended(ok = false)
                InstallStatus.Cancelled -> ended(ok = null)
                null -> if (running != null) ended(ok = instances.get(instanceId)?.installed == true)
            }
        }
    }

    /** [ok] null means cancelled. */
    private suspend fun ended(ok: Boolean?) {
        val started = running ?: return
        running = null
        val before = _state.value.instance?.settings?.runtimeOverride
        val instance = instances.get(instanceId)
        val event = if (started is VersionEvent.Changed && before != null && instance?.settings?.runtimeOverride == null) VersionEvent.Changed(before) else started
        _state.update {
            it.copy(
                instance = instance ?: it.instance,
                installing = false,
                progress = null,
                error = if (ok == false) VersionError.Failed else null,
            )
        }
        if (ok == true) {
            reset()
            _events.send(event)
        }
    }
}
