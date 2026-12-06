package com.phonelauncher.app.ui.instance.mods

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.ModIcons
import com.phonelauncher.app.domain.ModRecheck
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.domain.displayName
import com.phonelauncher.app.domain.installsTurnedOff
import com.phonelauncher.app.domain.jarLabels
import com.phonelauncher.app.ui.content.ContentItem
import com.phonelauncher.app.ui.content.ContentTrash
import com.phonelauncher.app.ui.instance.pages.FolderRef
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.content.mods.ModUpdateResult
import com.phonelauncher.content.mods.ModUpdates
import com.phonelauncher.content.mods.lockKey
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.isControllerMod
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The Change version sheet: versions of one installed mod that fit the instance. */
data class VersionPick(val fileName: String, val name: String, val current: String?, val versions: List<ModMetadata>? = null, val failed: Boolean = false)

data class ModsUiState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val instance: Instance? = null,
    val mods: List<InstalledMod> = emptyList(),
    val jarNames: Map<String, String> = emptyMap(),
    val jarVersions: Map<String, String> = emptyMap(),
    val icons: Map<String, ImageBitmap> = emptyMap(),
    val locked: Set<String> = emptySet(),
    /** Newer versions found by the last check, by file name. */
    val updates: Map<String, ModMetadata> = emptyMap(),
    val checking: Boolean = false,
    /** Name of the mod being updated or installed right now. */
    val working: String? = null,
    val query: String = "",
    val selected: Set<String> = emptySet(),
    val removing: Set<String> = emptySet(),
    val onlyWarnings: Boolean = false,
    val onlyUpdates: Boolean = false,
    val versionPick: VersionPick? = null,
    /** Set after Verify dependencies found missing ones. */
    val missingDeps: List<RequiredMod>? = null,
) {
    fun nameOf(mod: InstalledMod) = mod.displayName(jarNames)

    private val present: List<InstalledMod> get() = mods.filter { it.fileName !in removing }

    val warnings: Int get() = present.count { it.enabled && it.warning() != null }

    val updateCount: Int get() = present.count { it.fileName in updates }

    val isEmpty: Boolean get() = present.isEmpty()

    /** A check or a change is running, so the list can't be edited. */
    val busy: Boolean get() = checking || working != null

    val visible: List<InstalledMod>
        get() = present.filter { m ->
            (query.isBlank() || nameOf(m).contains(query.trim(), ignoreCase = true) || m.fileName.contains(query.trim(), ignoreCase = true)) &&
                (!onlyWarnings || (m.enabled && m.warning() != null)) &&
                (!onlyUpdates || m.fileName in updates)
        }

    fun item(m: InstalledMod) = ContentItem(
        key = m.fileName,
        name = nameOf(m),
        version = m.metadata?.version ?: jarVersions[m.fileName],
        enabled = m.enabled,
        icon = icons[m.fileName],
        updateTo = updates[m.fileName]?.let { it.version ?: it.name },
        warning = m.warning(),
        locked = m.lockKey in locked,
        source = m.metadata?.source,
        modifiedEpochMs = m.modifiedEpochMs,
        controller = m.verdict.isControllerMod,
    )

    fun selectedMods(): List<InstalledMod> = mods.filter { it.fileName in selected }
}

fun InstalledMod.warning(): Level? = verdict?.level?.takeIf { it == Level.RISKY || it == Level.BROKEN }

/** Where a mod's project lives on the web, when it came from a store. */
fun InstalledMod.homepage(): String? = metadata?.homepage()

/** Where the project of a file from a store lives on the web. */
fun ModMetadata.homepage(): String? = when (source) {
    ModSource.MODRINTH -> projectId?.let { id ->
        val path = when (projectType) {
            ProjectType.RESOURCEPACK -> "resourcepack"
            ProjectType.SHADER -> "shader"
            ProjectType.DATAPACK -> "datapack"
            else -> "mod"
        }
        "https://modrinth.com/$path/$id"
    }
    ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> null
}

sealed interface ModsEvent {
    data class Checked(val found: Int) : ModsEvent
    data object CheckFailed : ModsEvent
    data class Updated(val count: Int, val wontWork: Int, val failed: Int) : ModsEvent
    data class Removed(val count: Int, val batch: ContentTrash.Batch?) : ModsEvent
    data object DepsOk : ModsEvent
    data object DepsCheckFailed : ModsEvent
    data class DepsInstalled(val count: Int, val failed: List<String>) : ModsEvent
    data class VersionChanged(val name: String, val version: String) : ModsEvent
    data class MetadataReset(val count: Int) : ModsEvent
    data object Failed : ModsEvent

    /** Refused because the game ([gameRunning]) or an install or another change is running. */
    data class Busy(val gameRunning: Boolean) : ModsEvent
}

@HiltViewModel(assistedFactory = ModsViewModel.Factory::class)
class ModsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val installer: ModInstaller,
    private val modIndex: ModIndex,
    private val locks: ModLocks,
    private val sources: ModSources,
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val paths: LauncherPaths,
    private val edits: ContentEdits,
    private val recheck: ModRecheck,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val modIcons: ModIcons? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ModsViewModel
    }

    private val _state = MutableStateFlow(ModsUiState())
    val state: StateFlow<ModsUiState> = _state.asStateFlow()
    private val _events = Channel<ModsEvent>(Channel.BUFFERED)
    val events: Flow<ModsEvent> = _events.receiveAsFlow()
    private val trash = ContentTrash(File(paths.cacheDir, "trash/$instanceId/mods"))
    private val _undo = MutableStateFlow<ModsEvent.Removed?>(null)

    /** The removal whose Undo is showing; held here so the snackbar comes back after a rotation. */
    val pendingUndo: StateFlow<ModsEvent.Removed?> = _undo.asStateFlow()
    val folder = FolderRef(paths.instancesDir, paths.modsDir(instanceId))
    val configFolder = FolderRef(paths.instancesDir, File(paths.gameDir(instanceId), "config"))

    private val updater get() = ModUpdates(sources.of(ModSource.MODRINTH), installer, paths, io)

    init {
        viewModelScope.launch {
            withContext(io) {
                trash.purgeAll()
                clearStaleDownloads(File(paths.cacheDir, "scan"))
            }
        }
        refresh()
    }

    /**
     * Runs a change to the mods folder through [ContentEdits]. Returns null when it ran, else the refusal, which the
     * caller sends once the page is no longer busy, so whoever sees an event can start the next action at once.
     */
    private suspend fun guarded(block: suspend () -> Unit): ModsEvent.Busy? = try {
        edits.edit(instanceId) { block() }
        null
    } catch (e: InstanceBusyException) {
        ModsEvent.Busy(e.gameRunning)
    }

    private var refreshJob: Job? = null
    private var iconJob: Job? = null
    private var versionsJob: Job? = null
    private val resetSha1s = ConcurrentHashMap.newKeySet<String>()
    private val pendingTrash = mutableMapOf<ContentTrash.Batch, Set<String>>()

    fun refresh(): Job {
        refreshJob?.cancel()
        iconJob?.cancel()
        val job = viewModelScope.launch {
            try {
                val instance = instances.get(instanceId) ?: run {
                    _state.update { it.copy(loading = false, missing = true) }
                    return@launch
                }
                val mods = installer.installed(instance)
                val locked = locks.load(instanceId)
                val currentJarNames = _state.value.jarNames
                val (sortedMods, names) = withContext(io) {
                    mods.sortedBy { m -> m.displayName(currentJarNames).lowercase() } to
                        mods.mapTo(HashSet(mods.size)) { it.fileName }
                }
                val cachedIcons = modIcons?.cached(sortedMods).orEmpty()
                _state.update { s ->
                    s.copy(
                        loading = false,
                        instance = instance,
                        mods = sortedMods,
                        locked = locked,
                        icons = cachedIcons,
                        updates = s.updates.filterKeys { it in names },
                        selected = s.selected.filterTo(mutableSetOf()) { it in names },
                    )
                }
                recheckIfStale(instance)
                loadIcons(instance, sortedMods)
                if (mods.any { it.metadata?.projectTitle == null || it.metadata?.version == null }) {
                    val jars = modIndex.jarLabels(instance)
                    val resorted = withContext(io) {
                        sortedMods.sortedBy { m -> m.displayName(jars.names).lowercase() }
                    }
                    _state.update { s ->
                        val merged = if (s.mods === sortedMods) resorted else s.mods.sortedBy { m -> m.displayName(jars.names).lowercase() }
                        s.copy(jarNames = jars.names, jarVersions = jars.versions, mods = merged)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false) }
                _events.send(ModsEvent.Failed)
            }
        }
        refreshJob = job
        return job
    }

    private var recheckJob: Job? = null

    private fun loadIcons(instance: Instance, mods: List<InstalledMod>) {
        val icons = modIcons ?: return
        iconJob = viewModelScope.launch {
            val pending = HashMap<String, ImageBitmap>()
            var flush: Job? = null
            fun show() {
                val loaded = synchronized(pending) { HashMap(pending).also { pending.clear() } }
                if (loaded.isEmpty()) return
                _state.update { s ->
                    val currentFiles = s.mods.mapTo(HashSet(s.mods.size)) { it.fileName }
                    s.copy(icons = s.icons + loaded.filterKeys { it in currentFiles })
                }
            }
            try {
                icons.load(
                    instance = instance,
                    mods = mods,
                    skipLookupSha1s = resetSha1s.toSet(),
                    onIcons = { loaded ->
                        synchronized(pending) { pending += loaded }
                        if (flush?.isActive != true) {
                            flush = launch {
                                delay(ICON_BATCH_MS)
                                show()
                            }
                        }
                    },
                    onMetadata = { updated ->
                        _state.update { s ->
                            s.copy(mods = s.mods.map { m -> updated[m.sha1.lowercase()]?.let { m.copy(metadata = it) } ?: m })
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            flush?.cancel()
            show()
        }
    }

    /** Saved verdicts made under other rules or another setup are checked again in the background. */
    private fun recheckIfStale(instance: Instance) {
        if (recheckJob?.isActive == true) return
        recheckJob = viewModelScope.launch {
            val checked = try {
                recheck.runIfStale(instance)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (checked != null) refresh()
        }
    }

    val openableSources: Set<ModSource> get() = sources.sources.toSet()

    fun setQuery(q: String) = _state.update { it.copy(query = q) }
    fun setOnlyWarnings(on: Boolean) = _state.update { it.copy(onlyWarnings = on) }
    fun setOnlyUpdates(on: Boolean) = _state.update { it.copy(onlyUpdates = on) }
    fun select(key: String) = _state.update { s -> s.copy(selected = if (key in s.selected) s.selected - key else s.selected + key) }
    fun selectAll() = _state.update { s -> s.copy(selected = s.visible.map { it.fileName }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }

    fun setEnabled(fileName: String, enabled: Boolean) = setEnabled(listOf(fileName), enabled)

    private fun setEnabled(fileNames: Collection<String>, enabled: Boolean) {
        val instance = _state.value.instance ?: return
        if (_state.value.busy) return
        val names = fileNames.toSet()
        val before = _state.value.mods.filter { it.fileName in names }.associate { it.fileName to it.enabled }
        _state.update { s -> s.copy(mods = s.mods.map { if (it.fileName in names) it.copy(enabled = enabled) else it }) }
        viewModelScope.launch {
            val undo = { _state.update { s -> s.copy(mods = s.mods.map { m -> before[m.fileName]?.let { m.copy(enabled = it) } ?: m }) } }
            try {
                val refused = guarded { names.forEach { installer.setEnabled(instance, it, enabled) } }
                if (refused != null) {
                    undo()
                    _events.send(refused)
                } else {
                    // Verdicts depend on which mods are on, so a check made for the old set is dropped and run again.
                    recheckJob?.cancel()
                    refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                undo()
                _events.send(ModsEvent.Failed)
            }
        }
    }

    /** Enable/Disable folded into one action: disables when any selected mod is on. */
    fun toggleSelected() {
        if (_state.value.busy) return
        val chosen = _state.value.selectedMods()
        setEnabled(chosen.map { it.fileName }, enabled = chosen.none { it.enabled })
        clearSelection()
    }

    fun removeSelected() = remove(_state.value.selected)

    fun remove(fileNames: Collection<String>) {
        val instance = _state.value.instance ?: return
        val names = fileNames.toSet()
        if (names.isEmpty() || _state.value.busy) return
        _state.update { it.copy(removing = it.removing + names, selected = emptySet()) }
        viewModelScope.launch {
            try {
                var batch: ContentTrash.Batch? = null
                val refused = guarded {
                    val dir = paths.modsDir(instanceId)
                    val files = names.flatMap { n -> listOf(File(dir, n), File(dir, n + DISABLED)) }
                    batch = withContext(io) { trash.move(files.filter { it.exists() }) }
                    // A mod list that isn't on disk (the demo) can't wait in the trash, so it goes at once.
                    if (batch!!.count == 0) names.forEach { installer.remove(instance, it) }
                }
                if (refused != null) {
                    _state.update { it.copy(removing = it.removing - names) }
                    _events.send(refused)
                    return@launch
                }
                val undoable = batch!!.count > 0
                if (undoable) {
                    pendingTrash[batch!!] = names
                    _undo.value?.batch?.let(::purge)
                    _undo.value = ModsEvent.Removed(names.size, batch)
                } else {
                    _events.send(ModsEvent.Removed(names.size, null))
                    refresh().join()
                    _state.update { it.copy(removing = it.removing - names) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(removing = it.removing - names) }
                _events.send(ModsEvent.Failed)
            }
        }
    }

    fun undo(batch: ContentTrash.Batch) {
        _undo.update { if (it?.batch === batch) null else it }
        viewModelScope.launch {
            withContext(io) { trash.restore(batch) }
            val batchNames = pendingTrash.remove(batch)
            refresh().join()
            _state.update { it.copy(removing = if (batchNames != null) it.removing - batchNames else emptySet()) }
        }
    }

    fun purge(batch: ContentTrash.Batch) {
        _undo.update { if (it?.batch === batch) null else it }
        viewModelScope.launch {
            withContext(io) { trash.purge(batch) }
            val batchNames = pendingTrash.remove(batch)
            refresh().join()
            _state.update { it.copy(removing = if (batchNames != null) it.removing - batchNames else emptySet()) }
        }
    }

    fun checkForUpdates() {
        val instance = _state.value.instance ?: return
        if (_state.value.checking || _state.value.working != null) return
        viewModelScope.launch {
            _state.update { it.copy(checking = true) }
            try {
                val s = _state.value
                var found: Map<String, ModMetadata>? = null
                val refused = guarded { found = updater.check(instance, s.mods.filter { it.fileName !in s.removing }, s.locked) }
                val result = found ?: run {
                    _state.update { it.copy(checking = false) }
                    refused?.let { _events.send(it) }
                    return@launch
                }
                _state.update { it.copy(checking = false, updates = result, onlyUpdates = false) }
                _events.send(ModsEvent.Checked(result.size))
            } catch (e: CancellationException) {
                _state.update { it.copy(checking = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(checking = false) }
                _events.send(ModsEvent.CheckFailed)
            }
        }
    }

    fun updateAll() = update(_state.value.updates.keys)

    fun updateSelected() {
        val chosen = _state.value.selected.filter { it in _state.value.updates }
        clearSelection()
        update(chosen)
    }

    /**
     * Locked mods are skipped even when an earlier check found an update for them. An update that won't work is
     * tried once more after the others, since it may need one of them.
     */
    fun update(fileNames: Collection<String>) {
        val instance = _state.value.instance ?: return
        if (_state.value.working != null || _state.value.checking) return
        _state.update { it.copy(working = "") }
        viewModelScope.launch {
            var done = 0
            val wontWork = mutableListOf<String>()
            var failed = 0
            suspend fun pass(names: Collection<String>) {
                for (name in names) {
                    val s = _state.value
                    val old = s.mods.firstOrNull { it.fileName == name } ?: continue
                    val meta = s.updates[name] ?: continue
                    if (old.lockKey in s.locked) continue
                    _state.update { it.copy(working = it.nameOf(old)) }
                    try {
                        when (replace(instance, old, meta, force = false)) {
                            is ModUpdateResult.Updated -> {
                                done++
                                _state.update { it.copy(updates = it.updates - name) }
                            }
                            is ModUpdateResult.WontWork -> wontWork += name
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                    }
                }
            }
            val refused = try {
                guarded {
                    pass(fileNames)
                    if (done > 0 && wontWork.isNotEmpty()) {
                        val retry = wontWork.toList()
                        wontWork.clear()
                        pass(retry)
                    }
                }
            } finally {
                _state.update { it.copy(working = null, onlyUpdates = false) }
                refresh()
            }
            _events.send(refused ?: ModsEvent.Updated(done, wontWork.size, failed))
        }
    }

    private suspend fun replace(instance: Instance, old: InstalledMod, meta: ModMetadata, force: Boolean): ModUpdateResult {
        val ctx = contexts.forInstance(instance)
        // Modrinth's update answer has no project title, so the name the list shows now goes with the new file.
        val titled = meta.copy(projectTitle = meta.projectTitle ?: old.metadata?.projectTitle ?: _state.value.jarNames[old.fileName])
        return updater.update(instance, old, titled, scan = { compat.deep(it, ctx, titled) }, force = force)
    }

    fun setLocked(fileNames: Collection<String>, locked: Boolean) {
        val keys = _state.value.mods.filter { it.fileName in fileNames }.map { it.lockKey }
        _state.update { s -> s.copy(locked = if (locked) s.locked + keys else s.locked - keys.toSet()) }
        clearSelection()
        viewModelScope.launch {
            try {
                locks.set(instanceId, keys, locked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(ModsEvent.Failed)
                refresh()
            }
        }
    }

    /**
     * Prism's Reset update metadata, for a mod the launcher took for the wrong project: the next check finds it again
     * by its hash. A lock moves to the file, since the project it was set on may be the wrong one.
     */
    fun resetMetadata() {
        val instance = _state.value.instance ?: return
        if (_state.value.busy) return
        val chosen = _state.value.selectedMods().filter { it.metadata != null }
        clearSelection()
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            try {
                val locked = _state.value.locked
                val relock = chosen.filter { it.lockKey in locked && it.metadata?.projectId != null }
                val refused = guarded {
                    installer.forgetMetadata(instance, chosen.map { it.sha1 })
                    if (relock.isNotEmpty()) {
                        locks.set(instanceId, relock.map { it.sha1 }, true)
                        locks.set(instanceId, relock.mapNotNull { it.metadata?.projectId }, false)
                    }
                }
                if (refused != null) {
                    _events.send(refused)
                    return@launch
                }
                resetSha1s += chosen.map { it.sha1.lowercase() }
                val names = chosen.map { it.fileName }.toSet()
                _state.update { it.copy(updates = it.updates - names) }
                _events.send(ModsEvent.MetadataReset(chosen.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(ModsEvent.Failed)
            } finally {
                refresh()
            }
        }
    }

    fun openVersions(fileName: String) {
        val s = _state.value
        val instance = s.instance ?: return
        val mod = s.mods.firstOrNull { it.fileName == fileName } ?: return
        val meta = mod.metadata ?: return
        val projectId = meta.projectId ?: return
        clearSelection()
        _state.update { it.copy(versionPick = VersionPick(fileName, s.nameOf(mod), meta.versionId)) }
        versionsJob?.cancel()
        versionsJob = viewModelScope.launch {
            try {
                val versions = sources.of(meta.source).versions(projectId, instance)
                _state.update { st ->
                    val pick = st.versionPick?.takeIf { it.fileName == fileName } ?: return@update st
                    st.copy(versionPick = pick.copy(versions = versions, failed = false))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { st ->
                    val pick = st.versionPick?.takeIf { it.fileName == fileName } ?: return@update st
                    st.copy(versionPick = pick.copy(failed = true))
                }
            }
        }
    }

    fun closeVersions() {
        versionsJob?.cancel()
        _state.update { it.copy(versionPick = null) }
    }

    /** The user picked this version, so a scan that says it won't work doesn't stop it; the chip will show it. */
    fun changeVersion(meta: ModMetadata) {
        val pick = _state.value.versionPick ?: return
        val instance = _state.value.instance ?: return
        val old = _state.value.mods.firstOrNull { it.fileName == pick.fileName } ?: return
        if (_state.value.working != null) return
        _state.update { it.copy(versionPick = null, working = pick.name) }
        viewModelScope.launch {
            val event = try {
                guarded { replace(instance, old, meta, force = true) } ?: run {
                    _state.update { it.copy(updates = it.updates - pick.fileName) }
                    ModsEvent.VersionChanged(pick.name, meta.version ?: meta.name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ModsEvent.Failed
            } finally {
                _state.update { it.copy(working = null) }
                refresh()
            }
            _events.send(event)
        }
    }

    /** Prism's Verify dependencies: required mods of turned-on mods that are missing or turned off. */
    fun verifyDependencies() {
        val instance = _state.value.instance ?: return
        if (_state.value.working != null) return
        viewModelScope.launch {
            _state.update { it.copy(checking = true) }
            try {
                val missing = withContext(io) {
                    val ctx = contexts.forInstance(instance)
                    val found = linkedMapOf<String, RequiredMod>()
                    for (mod in ctx.installedMods.filter { it.enabled }) {
                        val meta = mod.metadata ?: continue
                        if (meta.source == ModSource.LOCAL || meta.source !in sources.sources) continue
                        RequiredMods(sources.of(meta.source), modIndex).resolve(meta, ctx).forEach { found.putIfAbsent(it.title, it) }
                    }
                    found
                }
                _state.update { it.copy(checking = false, missingDeps = missing.values.toList().takeIf { l -> l.isNotEmpty() }) }
                if (missing.isEmpty()) _events.send(ModsEvent.DepsOk)
            } catch (e: CancellationException) {
                _state.update { it.copy(checking = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(checking = false) }
                _events.send(ModsEvent.DepsCheckFailed)
            }
        }
    }

    fun closeDeps() = _state.update { it.copy(missingDeps = null) }

    /** Turns on or downloads each missing required mod; a download whose scan says it won't work is left out. */
    fun installDeps() {
        val instance = _state.value.instance ?: return
        val pending = _state.value.missingDeps ?: return
        if (_state.value.working != null) return
        _state.update { it.copy(missingDeps = null, working = "") }
        viewModelScope.launch {
            var done = 0
            val failed = mutableListOf<String>()
            val refused = try {
                guarded { installEach(instance, pending, failed) { done++ } }
            } finally {
                _state.update { it.copy(working = null) }
                refresh()
            }
            _events.send(refused ?: ModsEvent.DepsInstalled(done, failed))
        }
    }

    private suspend fun installEach(instance: Instance, pending: List<RequiredMod>, failed: MutableList<String>, onDone: () -> Unit) {
        for (r in pending) {
            _state.update { it.copy(working = r.title) }
            var file: File? = null
            try {
                r.turnOn?.let { installer.setEnabled(instance, it, true) }
                val meta = r.meta
                if (meta != null) {
                    file = installer.fetch(meta)
                    val verdict = compat.deep(file, contexts.forInstance(instance), meta)
                    if (verdict.level == Level.BROKEN && !verdict.installsTurnedOff) {
                        failed += r.title
                        continue
                    }
                    installer.install(file, meta, instance, verdict, enabled = !verdict.isControllerMod)
                    file = null
                }
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += r.title
            } finally {
                file?.let { f -> withContext(NonCancellable + io) { f.delete() } }
            }
        }
    }

    private companion object {
        const val DISABLED = ".disabled"
        const val ICON_BATCH_MS = 100L
    }
}

/** Deletes downloads a closed page left half done. One still being written was touched within the hour. */
internal fun clearStaleDownloads(dir: File, now: Long = System.currentTimeMillis()) {
    for (f in dir.listFiles().orEmpty()) {
        if (f.isDirectory) {
            val stale = now - f.lastModified() > STALE_MS
            clearStaleDownloads(f, now)
            if (stale && f.list().isNullOrEmpty()) f.delete()
        } else if ((f.name.endsWith(".part") || f.name.endsWith(".validator")) && now - f.lastModified() > STALE_MS) {
            f.delete()
        }
    }
}

private const val STALE_MS = 60 * 60 * 1000L
