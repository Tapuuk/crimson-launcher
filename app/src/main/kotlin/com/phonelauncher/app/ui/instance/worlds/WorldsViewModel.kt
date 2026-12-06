package com.phonelauncher.app.ui.instance.worlds

import com.phonelauncher.app.share.ShareFiles
import com.phonelauncher.app.ui.instance.pages.FolderRef
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.content.worlds.WorldBackup
import com.phonelauncher.content.worlds.WorldInfo
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.content.worlds.NotEnoughSpaceException
import com.phonelauncher.content.worlds.WorldTooLargeException
import com.phonelauncher.content.worlds.WorldInUseException
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.engine.launch.LaunchArgs
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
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

data class WorldsUiState(
    val loading: Boolean = true,
    val instanceName: String = "",
    /** False before 1.20: the game can't be told to open a world on start. */
    val canJoin: Boolean = true,
    val worlds: List<WorldInfo> = emptyList(),
    val backups: List<WorldBackup> = emptyList(),
    val busy: Boolean = false,
)

sealed interface WorldsEvent {
    data class Deleted(val name: String) : WorldsEvent
    data class Renamed(val name: String) : WorldsEvent
    data class Copied(val name: String) : WorldsEvent
    data class BackedUp(val name: String) : WorldsEvent
    data class Saved(val name: String) : WorldsEvent
    data class Restored(val name: String) : WorldsEvent
    data class Imported(val name: String) : WorldsEvent
    data class IconReset(val name: String) : WorldsEvent
    data class ShareReady(val file: File) : WorldsEvent
    data object ImportFailed : WorldsEvent
    data object Failed : WorldsEvent
    data object NoSpace : WorldsEvent
    data object TooBigToBackUp : WorldsEvent
    data class Busy(val gameRunning: Boolean) : WorldsEvent
}

@HiltViewModel(assistedFactory = WorldsViewModel.Factory::class)
class WorldsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    paths: LauncherPaths,
    private val files: LocalFiles,
    private val launcher: LaunchController,
    private val edits: ContentEdits,
    @param:ShareDir private val shareDir: File,
    private val startup: Startup,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val dataPackTargets: DataPackTargets,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): WorldsViewModel
    }

    private val store = WorldStore(paths.gameDir(instanceId))
    val folder = FolderRef(paths.instancesDir, store.savesDir)
    private val importDir = File(paths.cacheDir, "world-import")
    private val exportDir = File(paths.cacheDir, "world-export")
    private val _state = MutableStateFlow(WorldsUiState())
    val state: StateFlow<WorldsUiState> = _state.asStateFlow()
    private val _events = Channel<WorldsEvent>(Channel.BUFFERED)
    val events: Flow<WorldsEvent> = _events.receiveAsFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                val instance = instances.get(instanceId)
                val (worlds, backups) = withContext(io) { store.list(sizes = false) to store.backups() }
                _state.update {
                    it.copy(
                        loading = false,
                        instanceName = instance?.name.orEmpty(),
                        canJoin = instance == null || LaunchArgs.hasQuickPlay(instance.minecraftVersion),
                        worlds = withKnownSizes(it.worlds, worlds),
                        backups = backups,
                    )
                }
                measureSizes(worlds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(loading = false) }
            }
        }
    }

    /** Reloads the list too, so a world deleted outside the launcher leaves it as Play says it's gone. */
    fun join(world: WorldInfo) {
        launcher.play(instanceId, quickPlay = QuickPlay.World(world.folder))
        refresh()
    }

    fun rename(world: WorldInfo, name: String) = act(WorldsEvent.Renamed(name.trim())) { store.rename(world.folder, name) }

    fun copy(world: WorldInfo, name: String) = act(WorldsEvent.Copied(name.trim())) { store.copy(world.folder, name.trim()) }

    fun delete(world: WorldInfo) = act(WorldsEvent.Deleted(world.name)) { store.delete(world.folder) }

    fun backup(world: WorldInfo) = act(WorldsEvent.BackedUp(world.name)) { store.backup(world.folder) }

    fun restore(backup: WorldBackup) = act(WorldsEvent.Restored(backup.worldFolder)) { store.restore(backup) }

    fun deleteBackup(backup: WorldBackup) = act(null) { store.deleteBackup(backup) }

    fun resetIcon(world: WorldInfo) = act(WorldsEvent.IconReset(world.name)) { store.resetIcon(world.folder) }

    /** Makes [world] the one the Data packs page opens on. */
    fun pickDataPacks(world: WorldInfo) = dataPackTargets.pick(instanceId, DataPackTarget.World(world.folder, world.name))

    /** Zips the world to a file the user picked, which survives uninstalling the launcher. */
    fun saveBackup(folder: String, uri: String) {
        run {
            val world = runCatching { store.read(folder, sizes = false) }.getOrNull() ?: return@run WorldsEvent.Failed
            store.checkRestorable(folder)
            val zip = exported(world)
            try {
                files.writeTo(uri) { out -> zip.inputStream().use { it.copyTo(out) } }
            } finally {
                zip.delete()
            }
            WorldsEvent.Saved(world.name)
        }
    }

    /** Zips the world into the share folder; the screen opens the share sheet on [WorldsEvent.ShareReady]. */
    fun share(world: WorldInfo) {
        run {
            val zip = exported(world)
            shareDir.mkdirs()
            ShareFiles.prune(shareDir, System.currentTimeMillis())
            val shared = File(shareDir, WorldStore.safeFolderName(world.name) + ".zip")
            try {
                if (!zip.renameTo(shared)) zip.copyTo(shared, overwrite = true)
            } finally {
                zip.delete()
            }
            WorldsEvent.ShareReady(shared)
        }
    }

    /** Only the zip holds the instance; copying it out to slow storage happens after Play may start. */
    private suspend fun exported(world: WorldInfo): File = stopped {
        exportDir.mkdirs()
        val zip = File.createTempFile("world-", ".zip", exportDir)
        try {
            zip.outputStream().use { store.export(world.folder, it) }
        } catch (e: Throwable) {
            zip.delete()
            throw e
        }
        zip
    }

    /** Waits for Startup's sweep, which clears the import folder and unfinished imports in saves/. */
    fun import(uri: String) {
        run(onError = WorldsEvent.ImportFailed) {
            startup.awaitMaintenance()
            val copy = files.copyInto(uri, importDir)
            val folder = try {
                stopped { copy.inputStream().use { store.import(it, copy.nameWithoutExtension) } }
            } finally {
                copy.delete()
            }
            reload()
            WorldsEvent.Imported(store.read(folder, sizes = false)?.name ?: folder)
        }
    }

    /** Every change to an existing world, and every read of one, waits until the game is stopped. */
    private suspend fun <T> stopped(block: suspend () -> T): T {
        startup.awaitMaintenance()
        return edits.edit(instanceId, EditKind.WORLDS, block)
    }

    private fun act(done: WorldsEvent?, block: () -> Unit) = run {
        stopped { block() }
        reload()
        done
    }

    private suspend fun reload() {
        val (worlds, backups) = store.list(sizes = false) to store.backups()
        _state.update { it.copy(worlds = withKnownSizes(it.worlds, worlds), backups = backups) }
        measureSizes(worlds)
    }

    private var sizesJob: Job? = null

    /** Sizes take a walk over every file of every world, so the list shows first and keeps the sizes it had until then. */
    private fun withKnownSizes(shown: List<WorldInfo>, fresh: List<WorldInfo>): List<WorldInfo> {
        val known = shown.associate { it.folder to it.sizeBytes }
        return fresh.map { w -> known[w.folder]?.let { w.copy(sizeBytes = it) } ?: w }
    }

    private fun measureSizes(worlds: List<WorldInfo>) {
        sizesJob?.cancel()
        sizesJob = viewModelScope.launch {
            val sizes = withContext(io) {
                val context = coroutineContext
                worlds.associate { w ->
                    context.ensureActive()
                    w.folder to runCatching { store.sizeOf(w.folder) }.getOrNull()
                }
            }
            _state.update { s -> s.copy(worlds = s.worlds.map { w -> sizes[w.folder]?.let { w.copy(sizeBytes = it) } ?: w }) }
        }
    }

    /** Runs one operation at a time, turning away the next until it ends; its result event goes out only after the next one would be accepted. */
    private fun run(onError: WorldsEvent = WorldsEvent.Failed, block: suspend () -> WorldsEvent?) {
        if (_state.value.busy) {
            _events.trySend(WorldsEvent.Busy(gameRunning = false))
            return
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val event = try {
                withContext(io) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                WorldsEvent.Busy(e.gameRunning)
            } catch (e: WorldInUseException) {
                WorldsEvent.Busy(gameRunning = true)
            } catch (e: NotEnoughSpaceException) {
                WorldsEvent.NoSpace
            } catch (e: WorldTooLargeException) {
                WorldsEvent.TooBigToBackUp
            } catch (e: Exception) {
                onError
            } finally {
                _state.update { it.copy(busy = false) }
            }
            event?.let { _events.send(it) }
        }
    }
}
