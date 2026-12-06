package com.phonelauncher.app.ui.instance.packs

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.ContentBatch
import com.phonelauncher.app.domain.ContentDownloads
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.ui.content.ContentItem
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.content.ContentTrash
import com.phonelauncher.app.ui.instance.mods.VersionPick
import com.phonelauncher.app.ui.instance.mods.homepage
import com.phonelauncher.app.ui.instance.pages.FolderRef
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.content.worlds.NotADataPackException
import com.phonelauncher.content.worlds.WorldDataPacks
import com.phonelauncher.content.worlds.WorldInUseException
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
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
import java.util.concurrent.atomic.AtomicLong

/**
 * [meta] is what the launcher saved when it downloaded the pack; null for a pack added from a file. [incompatible]: made
 * for another resource pack format than the game reads. [disabledInGame]: the world's level.dat lists the data pack as
 * disabled with `/datapack disable`, so the game skips it.
 */
data class PackRow(
    val pack: Pack,
    val icon: ImageBitmap?,
    val meta: ModMetadata? = null,
    val incompatible: Boolean = false,
    val disabledInGame: Boolean = false,
) {
    fun item(updateTo: ModMetadata? = null, locked: Boolean = false, disabledInGameLabel: String? = null) = ContentItem(
        key = pack.fileName,
        name = pack.name,
        version = disabledInGameLabel?.takeIf { disabledInGame } ?: meta?.version ?: pack.description,
        enabled = pack.enabled,
        warning = Level.RISKY.takeIf { incompatible },
        icon = icon,
        iconUrl = meta?.iconUrl,
        updateTo = updateTo?.let { it.version ?: it.name },
        locked = locked,
        source = meta?.source,
        modifiedEpochMs = pack.modifiedEpochMs,
    )

    val homepage: String? get() = meta?.homepage()
}

/** The mods that run shader packs. */
enum class ShaderLoader(val title: String) { IRIS("Iris"), OCULUS("Oculus"), OPTIFINE("OptiFine") }

/** What installing a shader loader from Modrinth would bring. */
sealed interface LoaderOffer {
    data object Checking : LoaderOffer
    data class Ready(val items: List<RequiredMod>) : LoaderOffer
    /** Neither Iris nor Oculus has a version for this instance. */
    data object None : LoaderOffer
    data object Failed : LoaderOffer
}

data class PacksUiState(
    val loading: Boolean = true,
    val instance: Instance? = null,
    /** Resource packs: turned-on ones in the game's order, highest priority first, then the rest by name. */
    val packs: List<PackRow> = emptyList(),
    val query: String = "",
    val selected: Set<String> = emptySet(),
    /** Packs waiting in the trash while Undo shows; hidden from the list. */
    val removing: Set<String> = emptySet(),
    /** Shader packs need one of these mods; false hides the hint. */
    val hasShaderMod: Boolean = true,
    /** The shader loader turned on, for the shader packs page. */
    val shaderLoader: ShaderLoader? = null,
    val offer: LoaderOffer? = null,
    /** The shader loader download this page started, while it runs. */
    val installing: ContentBatch? = null,
    /** Asks to install a shader loader after shader packs were added to an instance without one. */
    val askLoader: Boolean = false,
    /** The resource pack format the instance's game reads; null when unknown. */
    val gameFormat: Int? = null,
    val packOptions: PackOptions = PackOptions.FILE,
    /** The worlds, and the global folder, the Data packs page can show; null for other pages. */
    /** Newer versions found by the last check, by file name. */
    val updates: Map<String, ModMetadata> = emptyMap(),
    val locked: Set<String> = emptySet(),
    /** Each pack's lock key, by file name, once known. */
    val lockKeys: Map<String, String> = emptyMap(),
    val checking: Boolean = false,
    /** Name of the pack being updated right now. */
    val working: String? = null,
    val versionPick: VersionPick? = null,
    val dataPackTargets: List<DataPackTarget>? = null,
    val dataPackTarget: DataPackTarget? = null,
) {
    val busy: Boolean get() = checking || working != null

    val updateCount: Int get() = packs.count { it.pack.fileName !in removing && it.pack.fileName in updates }

    fun isLocked(fileName: String) = lockKeys[fileName]?.let { it in locked } == true

    fun item(row: PackRow, disabledInGameLabel: String? = null) = row.item(updates[row.pack.fileName], isLocked(row.pack.fileName), disabledInGameLabel)

    val visible: List<PackRow>
        get() = packs.filter { it.pack.fileName !in removing && (query.isBlank() || it.pack.name.contains(query.trim(), ignoreCase = true)) }

    /** Turned-on resource packs, highest priority first; Move up and down swap within it. */
    val order: List<String>
        get() = packs.filter { it.pack.enabled && it.pack.fileName !in removing }.map { it.pack.fileName }
}

sealed interface PacksEvent {
    data class Removed(val count: Int, val batch: ContentTrash.Batch) : PacksEvent
    data class Added(val count: Int) : PacksEvent
    data object Failed : PacksEvent
    data class Checked(val found: Int) : PacksEvent
    data object CheckFailed : PacksEvent
    data class Updated(val count: Int, val failed: Int) : PacksEvent
    data class VersionChanged(val name: String, val version: String) : PacksEvent

    /** Refused because the game ([gameRunning]) or an install or another change is running. */
    data class Busy(val gameRunning: Boolean) : PacksEvent
    data class LoaderFailed(val titles: List<String>) : PacksEvent
    /** A pick for a world wasn't a data pack; [nestedIn] names the one folder holding pack.mcmeta when it is one too deep. */
    data class NotADataPack(val nestedIn: String?) : PacksEvent
}

@HiltViewModel(assistedFactory = PacksViewModel.Factory::class)
class PacksViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    @Assisted val kind: ContentKind,
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val paths: LauncherPaths,
    private val files: LocalFiles,
    private val edits: ContentEdits,
    private val modIndex: ModIndex,
    private val sources: ModSources,
    private val locks: ModLocks,
    private val contexts: CompatContexts,
    private val downloads: ContentDownloads,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val dataPackTargets: DataPackTargets? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String, kind: ContentKind): PacksViewModel
    }

    private val _state = MutableStateFlow(PacksUiState())
    val state: StateFlow<PacksUiState> = _state.asStateFlow()
    private val _events = Channel<PacksEvent>(Channel.BUFFERED)
    val events: Flow<PacksEvent> = _events.receiveAsFlow()

    private val gameDir get() = paths.gameDir(instanceId)
    private val dir: File?
        get() = when (kind) {
            ContentKind.DATA_PACKS -> _state.value.dataPackTarget?.let { t -> dataPackTargets?.dir(instanceId, t) }
            else -> File(gameDir, kind.folder)
        }
    private val world: DataPackTarget.World?
        get() = (_state.value.dataPackTarget as? DataPackTarget.World)?.takeIf { kind == ContentKind.DATA_PACKS }
    private val dataPackFolder: DataPackFolder?
        get() = _state.value.dataPackTarget?.takeIf { kind == ContentKind.DATA_PACKS }?.let(DataPackTargets::folder)
    private val importDir = File(paths.cacheDir, "pack-import")

    private fun packsOf(world: DataPackTarget.World): WorldDataPacks = WorldStore(gameDir).dataPacks(world.folder)

    /** A change to a world's packs holds the instance lock and waits for the game to close the world, as the Worlds page does. */
    private suspend fun <T> changing(world: DataPackTarget.World?, block: suspend () -> T): T {
        if (world == null) return withContext(io) { block() }
        return edits.edit(instanceId, EditKind.WORLDS) {
            withContext(io) {
                WorldStore(gameDir).checkNotInUse(world.folder)
                block()
            }
        }
    }

    /** Like [changing], and outside a world the change also goes through [ContentEdits], so nothing changes while the game runs. */
    private suspend fun <T> editing(world: DataPackTarget.World?, block: suspend () -> T): T =
        if (world != null) changing(world, block) else edits.edit(instanceId) { withContext(io) { block() } }

    private fun failure(e: Exception): PacksEvent = when (e) {
        is InstanceBusyException -> PacksEvent.Busy(e.gameRunning)
        is WorldInUseException -> PacksEvent.Busy(gameRunning = true)
        else -> PacksEvent.Failed
    }

    private fun worldRows(world: DataPackTarget.World): List<PackRow> {
        val packs = packsOf(world)
        return try {
            packs.list().map { p ->
                val icon = runCatching { PackFiles.read(packs.fileOf(p.name)).icon }.getOrNull()
                PackRow(Pack(p.name, p.enabled, p.description, icon, p.sizeBytes), icon?.let(::decode), disabledInGame = p.disabledInGame)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
    private val trash = ContentTrash(File(paths.cacheDir, "trash/$instanceId/${kind.folder}"))
    /** Null on Data packs until a world or the global folder is chosen. */
    val folder: FolderRef? get() = dir?.let { FolderRef(paths.instancesDir, it) }
    private val updater get() = PackUpdates(sources.of(ModSource.MODRINTH), mods, io)

    /** Pack zips have updates on Modrinth, and data packs too once a world or folder is chosen; folders have none. */
    val canCheckUpdates: Boolean
        get() = kind == ContentKind.RESOURCE_PACKS || kind == ContentKind.SHADER_PACKS || (kind == ContentKind.DATA_PACKS && _state.value.dataPackTarget != null)
    private val resourcePacks = kind == ContentKind.RESOURCE_PACKS
    private var offerJob: Job? = null
    private var installStarted = false
    private val pendingTrash = mutableMapOf<ContentTrash.Batch, Set<String>>()
    private val _undo = MutableStateFlow<PacksEvent.Removed?>(null)

    /** The removal whose Undo is showing; held here so the snackbar comes back after a rotation. */
    val pendingUndo: StateFlow<PacksEvent.Removed?> = _undo.asStateFlow()
    private var refreshJob: Job? = null
    private val refreshSeq = AtomicLong(0)

    init {
        viewModelScope.launch { withContext(io) { trash.purgeAll() } }
        refresh()
        if (kind == ContentKind.SHADER_PACKS) {
            viewModelScope.launch {
                downloads.batches.collect { all ->
                    if (!installStarted) return@collect
                    val batch = all[instanceId] ?: return@collect
                    _state.update { it.copy(installing = batch.takeIf { b -> !b.finished }) }
                    if (batch.finished) {
                        installStarted = false
                        downloads.dismiss(instanceId)
                        if (batch.failed.isNotEmpty()) _events.send(PacksEvent.LoaderFailed(batch.failed.map { it.title }))
                        _state.update { it.copy(offer = null) }
                        refresh()
                    }
                }
            }
        }
    }

    fun refresh(): Job {
        val seq = refreshSeq.incrementAndGet()
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            try {
                val instance = instances.get(instanceId)
                if (kind == ContentKind.DATA_PACKS && instance != null) loadDataPackTargets(instance)
                val gameFormat = if (resourcePacks && instance != null) withContext(io) { ResourcePacks.gameFormat(paths, instance) } else null
                val style = if (resourcePacks && instance != null) withContext(io) { ResourcePacks.packOptions(paths, instance) } else PackOptions.FILE
                val known = instance?.let { if (kind == ContentKind.DATA_PACKS) emptyMap() else knownPacks(it) }.orEmpty()
                val loader = if (kind == ContentKind.SHADER_PACKS && instance != null) shaderLoader(instance) else Detected(null, known = true)
                val world = world
                val (rows, order) = withContext(io) {
                    if (world != null) return@withContext worldRows(world) to emptyList()
                    val order = if (resourcePacks) OptionsTxt.enabledPacks(gameDir, style) else emptyList()
                    val active = loader.loader?.let { ShaderConfig.active(gameDir, it) }
                    dir?.let(PackFiles::list).orEmpty().map { p ->
                        val on = p.enabled && when {
                            resourcePacks -> p.fileName in order
                            loader.loader != null -> p.fileName == active
                            else -> true
                        }
                        PackRow(
                            p.copy(enabled = on),
                            p.icon?.let(::decode),
                            known[p.fileName],
                            incompatible = gameFormat != null && p.formats?.fits(gameFormat) == false,
                        )
                    } to order
                }.let { (rows, order) -> (if (kind == ContentKind.DATA_PACKS && instance != null) withDataPackMeta(instance, rows) else rows) to order }
                val shaderMod = kind != ContentKind.SHADER_PACKS || instance == null || !loader.known || loader.loader != null
                val locked = locks.load(instanceId)
                val keys = lockKeys(rows, locked)
                val (sortedRows, names) = withContext(io) {
                    sorted(rows, order) to rows.mapTo(HashSet(rows.size)) { it.pack.fileName }
                }
                if (refreshSeq.get() != seq) return@launch
                _state.update { s ->
                    s.copy(
                        loading = false,
                        instance = instance,
                        packs = sortedRows,
                        hasShaderMod = shaderMod,
                        shaderLoader = loader.loader,
                        gameFormat = gameFormat,
                        packOptions = style,
                        offer = if (shaderMod) null else s.offer,
                        askLoader = s.askLoader && !shaderMod,
                        locked = locked,
                        lockKeys = keys,
                        updates = s.updates.filterKeys { it in names },
                        selected = s.selected.filterTo(mutableSetOf()) { it in names },
                    )
                }
                if (!shaderMod && instance?.loader != Loader.VANILLA && _state.value.offer == null) checkOffer()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (refreshSeq.get() == seq) _state.update { it.copy(loading = false) }
            } finally {
                // Keep loading = true when a newer refresh replaced this one.
                if (refreshSeq.get() == seq) {
                    _state.update { if (it.loading) it.copy(loading = false) else it }
                }
            }
        }
        refreshJob = job
        return job
    }

    /** A pack's project when known; a pack added by hand is hashed only when something is locked by hash. */
    private suspend fun lockKeys(rows: List<PackRow>, locked: Set<String>): Map<String, String> {
        val byProject = rows.mapNotNull { r -> r.meta?.projectId?.let { r.pack.fileName to it } }.toMap()
        if (locked.isEmpty()) return byProject
        val rest = rows.map { it.pack.fileName }.filter { it !in byProject }
        return byProject + (dir?.let { updater.hashes(it, rest) }.orEmpty())
    }

    /** [block] under the instance lock, and for a world's data packs the worlds lock with the world closed, as [changing]. */
    private suspend fun guarded(world: DataPackTarget.World?, block: suspend () -> Unit): Boolean = try {
        if (world != null) changing(world) { block() } else edits.edit(instanceId) { block() }
        true
    } catch (e: InstanceBusyException) {
        _events.send(PacksEvent.Busy(e.gameRunning))
        false
    } catch (e: WorldInUseException) {
        _events.send(PacksEvent.Busy(gameRunning = true))
        false
    }

    /** What the launcher saved about each data pack zip when it put it there, found by the zip's SHA-1. */
    private suspend fun withDataPackMeta(instance: Instance, rows: List<PackRow>): List<PackRow> {
        val dir = dir ?: return rows
        return try {
            val sha1s = updater.hashes(dir, rows.map { it.pack.fileName })
            val meta = mods.metadataOf(instance, sha1s.values)
            rows.map { r -> sha1s[r.pack.fileName]?.let(meta::get)?.let { r.copy(meta = it) } ?: r }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            rows
        }
    }

    fun checkForUpdates() {
        val instance = _state.value.instance ?: return
        val dir = dir ?: return
        if (!canCheckUpdates || _state.value.busy) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            try {
                val s = _state.value
                val found = updater.check(instance, kind, dir, s.packs.filter { it.pack.fileName !in s.removing }, s.locked)
                _state.update { it.copy(checking = false, updates = found) }
                _events.send(PacksEvent.Checked(found.size))
            } catch (e: CancellationException) {
                _state.update { it.copy(checking = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(checking = false) }
                _events.send(PacksEvent.CheckFailed)
            }
        }
    }

    fun updateAll() = update(_state.value.updates.keys)

    fun updateSelected() {
        val chosen = _state.value.selected.filter { it in _state.value.updates }
        clearSelection()
        update(chosen)
    }

    /** Locked packs are skipped even when an earlier check found an update for them. */
    fun update(fileNames: Collection<String>) {
        val instance = _state.value.instance ?: return
        val dir = dir ?: return
        if (_state.value.busy || fileNames.isEmpty()) return
        val world = world
        val into = dataPackFolder
        _state.update { it.copy(working = "") }
        viewModelScope.launch {
            var done = 0
            var failed = 0
            try {
                val ran = guarded(world) {
                    for (name in fileNames) {
                        val s = _state.value
                        val row = s.packs.firstOrNull { it.pack.fileName == name } ?: continue
                        val meta = s.updates[name] ?: continue
                        if (s.isLocked(name)) continue
                        _state.update { it.copy(working = row.pack.name) }
                        try {
                            updater.update(instance, kind, dir, gameDir, name, meta, into)
                            done++
                            _state.update { it.copy(updates = it.updates - name) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed++
                        }
                    }
                }
                if (ran) _events.send(PacksEvent.Updated(done, failed))
            } finally {
                _state.update { it.copy(working = null) }
                refresh()
            }
        }
    }

    /** Modrinth versions of one pack that fit the game, for Change version. */
    fun openVersions(fileName: String) {
        val s = _state.value
        val instance = s.instance ?: return
        val row = s.packs.firstOrNull { it.pack.fileName == fileName } ?: return
        val meta = row.meta?.takeIf { canCheckUpdates && it.source == ModSource.MODRINTH } ?: return
        val projectId = meta.projectId ?: return
        clearSelection()
        _state.update { it.copy(versionPick = VersionPick(fileName, row.pack.name, meta.versionId)) }
        viewModelScope.launch {
            try {
                val versions = sources.of(ModSource.MODRINTH).versions(projectId, instance, kind.projectType)
                _state.update { st -> st.copy(versionPick = st.versionPick?.takeIf { it.fileName == fileName }?.copy(versions = versions)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { st -> st.copy(versionPick = st.versionPick?.takeIf { it.fileName == fileName }?.copy(failed = true)) }
            }
        }
    }

    fun closeVersions() = _state.update { it.copy(versionPick = null) }

    fun changeVersion(meta: ModMetadata) {
        val pick = _state.value.versionPick ?: return
        val instance = _state.value.instance ?: return
        val dir = dir ?: return
        if (_state.value.busy) return
        val world = world
        val into = dataPackFolder
        _state.update { it.copy(versionPick = null, working = pick.name) }
        viewModelScope.launch {
            try {
                if (!guarded(world) { updater.update(instance, kind, dir, gameDir, pick.fileName, meta, into) }) return@launch
                _state.update { it.copy(updates = it.updates - pick.fileName) }
                _events.send(PacksEvent.VersionChanged(pick.name, meta.version ?: meta.name))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(PacksEvent.Failed)
            } finally {
                _state.update { it.copy(working = null) }
                refresh()
            }
        }
    }

    fun setLocked(fileNames: Collection<String>, locked: Boolean) {
        val names = fileNames.toSet()
        clearSelection()
        viewModelScope.launch {
            try {
                val s = _state.value
                val keys = s.lockKeys + (dir?.let { d -> updater.hashes(d, names.filter { it !in s.lockKeys }) }.orEmpty())
                val chosen = names.mapNotNull { keys[it] }
                _state.update { it.copy(lockKeys = keys, locked = if (locked) it.locked + chosen else it.locked - chosen.toSet()) }
                locks.set(instanceId, chosen, locked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(PacksEvent.Failed)
                refresh()
            }
        }
    }

    private suspend fun knownPacks(instance: Instance): Map<String, ModMetadata> = try {
        mods.packs(instance, kind.projectType).filter { it.fileName != null }.associateBy { it.fileName!! }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }

    /** Turned-on resource packs in [order] (highest priority first), then the rest by name. */
    private fun sorted(rows: List<PackRow>, order: List<String>): List<PackRow> {
        if (!resourcePacks) return rows
        val rank = order.withIndex().associate { (i, name) -> name to i }
        val (on, off) = rows.partition { it.pack.enabled }
        return on.sortedBy { rank[it.pack.fileName] ?: Int.MAX_VALUE } + off
    }

    private suspend fun loadDataPackTargets(instance: Instance) {
        val targets = try {
            dataPackTargets?.of(instance, listing = true).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val chosen = _state.value.dataPackTarget?.takeIf { it in targets } ?: dataPackTargets?.preferred(instanceId, targets)
        _state.update { it.copy(dataPackTargets = targets, dataPackTarget = chosen) }
    }

    /** Shows another world's data packs, and makes it the one Download offers first. */
    fun chooseDataPackTarget(target: DataPackTarget) {
        if (target == _state.value.dataPackTarget) return
        dataPackTargets?.pick(instanceId, target)
        _state.update { it.copy(dataPackTarget = target, selected = emptySet(), query = "", loading = true) }
        refresh()
    }

    private fun decode(bytes: ByteArray): ImageBitmap? = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: RuntimeException) {
        null
    }

    private class Detected(val loader: ShaderLoader?, val known: Boolean)

    private suspend fun shaderLoader(instance: Instance): Detected = try {
        Detected(shaderLoaderOf(mods.installed(instance), modIndex.modIds(instance)), known = true)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Detected(null, known = false)
    }

    /** Finds what installing a shader loader would bring, from Modrinth. */
    fun checkOffer() {
        val instance = _state.value.instance ?: return
        if (offerJob?.isActive == true) return
        _state.update { it.copy(offer = LoaderOffer.Checking) }
        offerJob = viewModelScope.launch {
            val offer = try {
                val found = RequiredMods(sources.of(ModSource.MODRINTH), modIndex).shaderLoader(contexts.forInstance(instance))
                when {
                    found == null -> null
                    found.isEmpty() -> LoaderOffer.None
                    else -> LoaderOffer.Ready(found)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                LoaderOffer.Failed
            }
            _state.update { it.copy(offer = offer, askLoader = it.askLoader && offer !is LoaderOffer.None && offer !is LoaderOffer.Failed) }
            if (offer == null) refresh()
        }
    }

    /** Downloads the offered shader loader and what it needs, in the background like Browse does. */
    fun installLoader() {
        val s = _state.value
        val instance = s.instance ?: return
        val offer = s.offer as? LoaderOffer.Ready ?: return
        _state.update { it.copy(askLoader = false) }
        installStarted = true
        if (!downloads.start(instance, offer.items)) {
            installStarted = false
            viewModelScope.launch { _events.send(PacksEvent.Busy(gameRunning = false)) }
        }
    }

    fun dismissAskLoader() = _state.update { it.copy(askLoader = false) }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun select(key: String) = _state.update { s -> s.copy(selected = if (key in s.selected) s.selected - key else s.selected + key) }

    fun selectAll() = _state.update { s -> s.copy(selected = s.visible.map { it.pack.fileName }.toSet()) }

    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }

    fun setEnabled(fileName: String, enabled: Boolean) = setEnabled(listOf(fileName), enabled)

    /**
     * Resource packs are turned on and off in `options.txt` like the game does; a pack renamed to `.disabled` is
     * renamed back when enabled. A shader pack is the one the shader loader runs, set in its config, so enabling one
     * swaps out the last. Other packs are renamed to and from `.disabled`, or switched in a world's data packs.
     * Nothing changes while the game runs.
     */
    fun setEnabled(fileNames: Collection<String>, enabled: Boolean) {
        val now = _state.value
        now.shaderLoader?.takeIf { kind == ContentKind.SHADER_PACKS }?.let { return setShader(it, fileNames, enabled) }
        val names = fileNames.toSet()
        val rows = now.packs.filter { it.pack.fileName in names }
        val before = rows.associate { it.pack.fileName to it.pack.enabled }
        fun mark(on: (String) -> Boolean?) = _state.update { s ->
            s.copy(packs = s.packs.map { r -> on(r.pack.fileName)?.let { r.copy(pack = r.pack.copy(enabled = it)) } ?: r })
        }
        val dir = dir ?: return
        val world = world
        mark { if (it in names) enabled else null }
        viewModelScope.launch {
            try {
                editing(world) {
                    rows.forEach { r ->
                        val name = r.pack.fileName
                        if (world != null) return@forEach packsOf(world).setEnabled(name, enabled)
                        if (!resourcePacks) return@forEach PackFiles.setEnabled(dir, name, enabled)
                        if (enabled) PackFiles.setEnabled(dir, name, true)
                        val listed = ResourcePacks.listAsIncompatible(r.pack.formats, now.gameFormat)
                        OptionsTxt.update(gameDir) { OptionsTxt.setResourcePack(it, name, enabled, listed, now.packOptions) }
                    }
                }
                if (resourcePacks) refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mark(before::get)
                _events.send(failure(e))
                refresh()
            }
        }
    }

    private fun setShader(loader: ShaderLoader, fileNames: Collection<String>, enabled: Boolean) {
        val dir = dir ?: return
        val rows = _state.value.packs
        val pick = if (enabled) rows.firstOrNull { it.pack.fileName in fileNames }?.pack?.fileName ?: return else null
        val turnOff = !enabled && rows.any { it.pack.enabled && it.pack.fileName in fileNames }
        if (!enabled && !turnOff) return
        val before = rows.associate { it.pack.fileName to it.pack.enabled }
        fun mark(on: (String) -> Boolean?) = _state.update { s ->
            s.copy(packs = s.packs.map { r -> on(r.pack.fileName)?.let { r.copy(pack = r.pack.copy(enabled = it)) } ?: r })
        }
        mark { if (pick != null) it == pick else if (it in fileNames) false else null }
        viewModelScope.launch {
            try {
                editing(null) {
                    pick?.let { PackFiles.setEnabled(dir, it, true) }
                    ShaderConfig.setActive(gameDir, loader, pick)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mark(before::get)
                _events.send(failure(e))
            }
            refresh()
        }
    }

    /** Moves a turned-on resource pack one place up or down in the game's order. */
    fun move(fileName: String, up: Boolean) {
        if (!resourcePacks) return
        val present = _state.value.packs.map { it.pack.fileName }.toSet()
        viewModelScope.launch {
            try {
                editing(null) { OptionsTxt.update(gameDir) { OptionsTxt.move(it, fileName, up, present) } }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(failure(e))
            }
        }
    }

    fun setSelectedEnabled(enabled: Boolean) {
        setEnabled(_state.value.selected, enabled)
        clearSelection()
    }

    fun removeSelected() = remove(_state.value.selected)

    fun remove(fileNames: Collection<String>) {
        val names = fileNames.toSet()
        val dir = dir
        if (names.isEmpty() || dir == null || _state.value.busy) return
        val world = world
        _state.update { it.copy(removing = it.removing + names, selected = emptySet()) }
        viewModelScope.launch {
            try {
                val batch = editing(world) {
                    trash.move(names.mapNotNull { if (world != null) packsOf(world).fileOf(it) else PackFiles.fileOf(dir, it) })
                }
                pendingTrash[batch] = names
                _undo.value?.batch?.let(::purge)
                _undo.value = PacksEvent.Removed(names.size, batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(removing = it.removing - names) }
                _events.send(failure(e))
            }
        }
    }

    fun undo(batch: ContentTrash.Batch) {
        val world = world
        _undo.update { if (it?.batch === batch) null else it }
        viewModelScope.launch {
            try {
                changing(world) { trash.restore(batch) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(failure(e))
            }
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

    /** Copies picked files into the pack folder; only `.zip` files are packs. A world takes only zips with pack.mcmeta at the top. */
    fun addFiles(uris: List<String>) {
        val dir = dir
        if (uris.isEmpty()) return
        val world = world
        viewModelScope.launch {
            if (dir == null) {
                _events.send(PacksEvent.Failed)
                return@launch
            }
            if (world != null) {
                addToWorld(world, uris)
                refresh()
                return@launch
            }
            try {
                val zips = withContext(io) { uris.filter { files.displayName(it).endsWith(".zip", ignoreCase = true) } }
                withContext(io) { zips.forEach { files.copyInto(it, dir) } }
                _events.send(if (zips.isEmpty()) PacksEvent.Failed else PacksEvent.Added(zips.size))
                if (zips.isNotEmpty() && kind == ContentKind.SHADER_PACKS) _state.update { it.copy(askLoader = !it.hasShaderMod) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.send(PacksEvent.Failed)
            }
            refresh()
        }
    }

    /** Each pick is copied out of the picker first, so the world stays locked only while the pack goes in. */
    private suspend fun addToWorld(world: DataPackTarget.World, uris: List<String>) {
        var added = 0
        var notPack: NotADataPackException? = null
        try {
            for (uri in uris) {
                val (name, copy) = withContext(io) { files.displayName(uri) to files.copyInto(uri, importDir) }
                try {
                    changing(world) { copy.inputStream().use { packsOf(world).add(it, name) } }
                    added++
                } catch (e: NotADataPackException) {
                    notPack = e
                } finally {
                    withContext(io) { copy.delete() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _events.send(failure(e))
            return
        }
        if (added > 0) _events.send(PacksEvent.Added(added))
        notPack?.let { _events.send(PacksEvent.NotADataPack(it.nestedIn.takeIf { added + 1 == uris.size })) }
    }

    val canDownload: Boolean
        get() = kind != ContentKind.SHADER_PACKS || _state.value.instance?.loader != Loader.VANILLA
}

/**
 * The shader loader among the enabled mods, known by the ids their jars declare or their Modrinth project, the way
 * [com.phonelauncher.app.domain.RequiredMods.shaderLoader] knows it. The file name counts only for a jar that declares
 * no ids, like OptiFine's, so add-ons named after a loader (irisflw, oculus-flywheel-compat) don't pass for it.
 * Oculus comes before Iris since its jars may also provide Iris's id.
 */
internal fun shaderLoaderOf(installed: List<InstalledMod>, jarIds: Map<String, List<String>>): ShaderLoader? {
    val on = installed.filter { it.enabled }
    fun runs(id: String, project: String?) = on.any { m ->
        val jar = jarIds[m.fileName].orEmpty()
        val declared = (jar + listOfNotNull(m.metadata?.modId)).map { it.lowercase() }
        id in declared || (project != null && m.metadata?.projectId == project) ||
            (declared.isEmpty() && m.fileName.lowercase().startsWith(id))
    }
    return when {
        runs("oculus", "GchcoXML") -> ShaderLoader.OCULUS
        runs("iris", "YL57xq9U") -> ShaderLoader.IRIS
        runs("optifine", null) -> ShaderLoader.OPTIFINE
        else -> null
    }
}
