package com.phonelauncher.app.ui.create

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.NewInstanceDefaultsApplier
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.NotEnoughSpaceException
import androidx.lifecycle.viewModelScope
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.VersionType
import com.phonelauncher.core.model.MinecraftVersionInfo
import com.phonelauncher.core.model.VersionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.SavedIcon
import com.phonelauncher.app.ui.home.groupName
import com.phonelauncher.app.ui.icons.InstanceIconChanger
import com.phonelauncher.app.ui.icons.storedFrame
import com.phonelauncher.core.model.InstanceIcon
import java.text.Collator
import javax.inject.Inject

data class CreateUiState(
    val loadingVersions: Boolean = true,
    val versions: List<MinecraftVersionInfo> = emptyList(),
    val versionTypes: Set<VersionType> = setOf(VersionType.RELEASE),
    val version: String? = null,
    val loader: Loader = Loader.VANILLA,
    val loaderVersions: List<String> = emptyList(),
    /** The loader's version list couldn't be fetched; Create waits for a retry. */
    val loaderError: Boolean = false,
    /** null means the newest, picked automatically. */
    val loaderVersion: String? = null,
    val name: String = "",
    val nameEdited: Boolean = false,
    /** The new instance's group, null for none. */
    val group: String? = null,
    /** The groups other instances use, for the group pick. */
    val groups: List<String> = emptyList(),
    /** A built-in icon key; [InstanceIcon.DEFAULT] keeps the loader's art. */
    val icon: String = InstanceIcon.DEFAULT,
    /** The frame picked for the icon, kept as picked while the loader can change; null uses the loader default. */
    val iconFrame: com.phonelauncher.core.model.IconFrame? = null,
    val progress: InstallProgress? = null,
    val installing: Boolean = false,
    val finishedId: String? = null,
    val error: String? = null,
    /** Bytes needed and free when the phone is too full to start. */
    val noSpace: Pair<Long, Long>? = null,
    /** No account may download game files; the screen asks to sign in instead. */
    val needsSignIn: Boolean = false,
    val offlineUnlocked: Boolean = false,
) {
    val autoLoaderVersion: String? get() = com.phonelauncher.content.versions.LoaderVersionOrder.preferred(loaderVersions)

    val canCreate: Boolean get() = version != null && name.isNotBlank() && !installing && !needsSignIn && !loaderError
}

@HiltViewModel
class CreateInstanceViewModel @Inject constructor(
    private val versions: VersionRepository,
    private val instances: InstanceRepository,
    private val work: InstallWork,
    private val gate: DownloadGate,
    private val saved: SavedStateHandle,
    modSources: ModSources,
    private val icons: InstanceIconChanger,
    private val defaultsApplier: NewInstanceDefaultsApplier? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(CreateUiState())
    val state: StateFlow<CreateUiState> = _state.asStateFlow()

    /** Sites whose modpacks can become a new instance. */
    val modpackSources: List<ModSource> = modSources.packSources
    val savedIcons: StateFlow<List<SavedIcon>> = icons.savedIcons
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var watchJob: Job? = null
    private var versionsJob: Job? = null
    private var loaderJob: Job? = null
    private var createJob: Job? = null
    private var iconJob: Job? = null

    private val _iconFailed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Fires when a picked image couldn't be used as an icon. */
    val iconFailed: SharedFlow<Unit> = _iconFailed

    init {
        viewModelScope.launch { gate.allowed.collect { ok -> _state.update { it.copy(needsSignIn = !ok) } } }
        viewModelScope.launch { gate.offlineUnlocked.collect { u -> _state.update { it.copy(offlineUnlocked = u) } } }
        viewModelScope.launch {
            instances.instances().collect { list ->
                val groups = list.mapNotNull { it.settings.group }.distinct().sortedWith(Collator.getInstance())
                _state.update { it.copy(groups = groups) }
            }
        }
        loadVersions()
        saved.get<String>(KEY_INSTALLING)?.let(::watch)
    }

    /** Shows the version list already known at once, then replaces it with the fresh one; a newer call wins. */
    fun loadVersions() {
        versionsJob?.cancel()
        versionsJob = viewModelScope.launch {
            _state.update { it.copy(loadingVersions = true, error = null) }
            val types = _state.value.versionTypes
            val snapshots = VersionType.SNAPSHOT in types
            val experiments = VersionType.EXPERIMENT in types
            val cached = versions.cachedMinecraftVersions(snapshots, experiments)?.filter { it.type in types }.orEmpty()
            if (cached.isNotEmpty()) showVersions(cached, loading = true)
            try {
                showVersions(versions.minecraftVersions(snapshots, experiments).filter { it.type in types }, loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loadingVersions = false, error = e.message) }
            }
        }
    }

    private fun showVersions(list: List<MinecraftVersionInfo>, loading: Boolean) {
        _state.update { s -> s.copy(loadingVersions = loading, versions = list, version = s.version?.takeIf { v -> list.any { it.id == v } } ?: list.firstOrNull()?.id) }
        refreshLoaderVersions()
        autoName()
    }

    /** Turns one version filter on or off; the last one left stays on. */
    fun toggleVersionType(type: VersionType) {
        val types = _state.value.versionTypes
        val next = if (type in types) types - type else types + type
        if (next.isEmpty()) return
        _state.update { it.copy(versionTypes = next) }
        loadVersions()
    }

    fun pickVersion(id: String) {
        _state.update { it.copy(version = id, loaderVersion = null) }
        refreshLoaderVersions()
        autoName()
    }

    fun pickLoader(loader: Loader) {
        _state.update { it.copy(loader = loader, loaderVersion = null) }
        refreshLoaderVersions()
        autoName()
    }

    fun pickLoaderVersion(v: String?) = _state.update { it.copy(loaderVersion = v) }

    fun setName(name: String) = _state.update { it.copy(name = name, nameEdited = true) }

    /** A typed name that matches an existing group, ignoring case, joins that group. */
    fun setGroup(name: String?) = _state.update { it.copy(group = groupName(name, it.groups)) }

    fun setIcon(key: String) {
        iconJob?.cancel()
        _state.update { it.copy(icon = key) }
    }

    /** Saves the image into the shared icon library at once, so every instance can pick it, then selects it. */
    fun setIconImage(uri: Uri) {
        iconJob?.cancel()
        iconJob = viewModelScope.launch {
            val key = icons.saveToLibrary(uri)
            if (key == null) {
                _iconFailed.tryEmit(Unit)
                return@launch
            }
            _state.update { it.copy(icon = key) }
        }
    }

    fun setIconFrame(frame: com.phonelauncher.core.model.IconFrame?) = _state.update { it.copy(iconFrame = frame) }

    fun refreshSavedIcons() {
        viewModelScope.launch { icons.refreshSaved() }
    }

    fun deleteSavedIcon(key: String) {
        viewModelScope.launch {
            if (icons.deleteSaved(key)) {
                _state.update { if (it.icon == key) it.copy(icon = InstanceIcon.DEFAULT) else it }
            }
        }
    }

    /**
     * Puts the loader's versions for the picked game version on screen: the known list at once, the fresh one when it
     * arrives. Each pick cancels the fetch of the one before, so the last tap wins and a quick run of taps costs one fetch.
     */
    private fun refreshLoaderVersions() {
        loaderJob?.cancel()
        val s = _state.value
        val v = s.version ?: return
        val loader = s.loader
        if (loader == Loader.VANILLA) {
            _state.update { it.copy(loaderVersions = emptyList(), loaderError = false) }
            return
        }
        _state.update { it.copy(loaderVersions = emptyList(), loaderError = false) }
        loaderJob = viewModelScope.launch {
            val cached = versions.cachedLoaderVersions(loader, v).orEmpty()
            if (cached.isNotEmpty()) _state.update { if (it.loader == loader && it.version == v) it.copy(loaderVersions = cached) else it }
            try {
                val list = versions.loaderVersions(loader, v)
                _state.update { if (it.loader == loader && it.version == v) it.copy(loaderVersions = list, loaderError = false) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cached.isEmpty()) _state.update { if (it.loader == loader && it.version == v) it.copy(loaderVersions = emptyList(), loaderError = true) else it }
            }
        }
    }

    fun retryLoaderVersions() = refreshLoaderVersions()

    private fun autoName() = _state.update { s ->
        if (s.nameEdited || s.version == null) s
        else s.copy(name = if (s.loader == Loader.VANILLA) s.version else "${s.loader.display()} ${s.version}")
    }

    fun create() {
        val s = _state.value
        if (!s.canCreate) return
        _state.update { it.copy(installing = true, error = null, noSpace = null, progress = null) }
        createJob?.cancel()
        createJob = viewModelScope.launch {
            var id: String? = null
            try {
                // An image picked just before Create may still be saving; wait so the instance gets it.
                iconJob?.join()
                val icon = _state.value.icon
                if (!gate.check()) throw SignInNeededException()
                val instance = instances.create(s.name.trim(), s.version!!, s.loader, s.loaderVersion ?: s.autoLoaderVersion)
                id = instance.id
                s.group?.let { group -> instances.edit(instance.id) { it.copy(settings = it.settings.copy(group = group)) } }
                if (icon != InstanceIcon.DEFAULT) icons.set(instance.id, icon)
                s.iconFrame?.let { storedFrame(s.loader, it) }?.let { icons.setFrame(instance.id, it) }
                defaultsApplier?.apply(instance)
                work.installInstance(instance.id, deleteOnFailure = true)
                saved[KEY_INSTALLING] = instance.id
                watch(instance.id)
            } catch (e: CancellationException) {
                id?.let { withContext(NonCancellable) { runCatching { instances.delete(it) } } }
                _state.update { it.copy(installing = false, progress = null) }
                throw e
            } catch (e: Exception) {
                id?.let { withContext(NonCancellable) { runCatching { instances.delete(it) } } }
                if (e is SignInNeededException) {
                    _state.update { it.copy(installing = false, needsSignIn = true) }
                    return@launch
                }
                val space = (e as? NotEnoughSpaceException)?.let { it.neededBytes to it.freeBytes }
                _state.update { it.copy(installing = false, error = e.message ?: "", noSpace = space) }
            }
        }
    }

    private fun watch(instanceId: String) {
        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            work.instance(instanceId).collect { status ->
                when (status) {
                    // Finished work is pruned after a while, so a missing record means the install ended.
                    null -> {
                        val instance = instances.get(instanceId)
                        if (instance?.installed == true) finish { it.copy(installing = false, finishedId = instanceId) }
                        else finish { it.copy(installing = false, progress = null, error = "") }
                    }
                    is InstallStatus.Running -> _state.update { it.copy(installing = true, progress = status.progress ?: it.progress) }
                    is InstallStatus.Done -> finish { it.copy(installing = false, finishedId = instanceId) }
                    is InstallStatus.Failed -> finish { it.copy(installing = false, progress = null, error = status.message ?: "") }
                    InstallStatus.Cancelled -> finish { it.copy(installing = false, progress = null) }
                }
            }
        }
    }

    private fun finish(change: (CreateUiState) -> CreateUiState) {
        saved.remove<String>(KEY_INSTALLING)
        _state.update(change)
        watchJob?.cancel()
    }

    fun cancel() {
        createJob?.cancel()
        saved.get<String>(KEY_INSTALLING)?.let(work::cancelInstance)
    }

    private fun Loader.display() = when (this) {
        Loader.VANILLA -> "Vanilla"
        Loader.FABRIC -> "Fabric"
        Loader.QUILT -> "Quilt"
        Loader.FORGE -> "Forge"
        Loader.NEOFORGE -> "NeoForge"
    }

    private companion object {
        const val KEY_INSTALLING = "installingId"
    }
}
