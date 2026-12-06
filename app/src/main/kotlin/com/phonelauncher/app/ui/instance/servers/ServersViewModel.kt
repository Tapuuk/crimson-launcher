package com.phonelauncher.app.ui.instance.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.engine.launch.LaunchArgs
import com.phonelauncher.content.worlds.ServerEdits
import com.phonelauncher.content.worlds.ServerEntry
import com.phonelauncher.content.worlds.ServerIcon
import com.phonelauncher.content.worlds.ServersDat
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.net.ServerListPing
import com.phonelauncher.core.net.ServerStatus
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64

sealed interface Ping {
    data object Pinging : Ping
    data class Ok(val status: ServerStatus) : Ping
    data object Failed : Ping
}

data class ServersUiState(
    val loading: Boolean = true,
    val instanceName: String = "",
    /** False before 1.6: the game can't be told to join a server on start. */
    val canJoin: Boolean = true,
    /** The visible entries of servers.dat, in the game's order. */
    val servers: List<ServerEntry> = emptyList(),
    /** Stable per-row IDs parallel to [servers], preserved across reloads and reorders. */
    val serverIds: List<Long> = emptyList(),
    /** Ping results by address. */
    val pings: Map<String, Ping> = emptyMap(),
)

sealed interface ServersEvent {
    data class Deleted(val names: List<String>) : ServersEvent
    data object SaveFailed : ServersEvent
    data class Busy(val gameRunning: Boolean) : ServersEvent
}

@HiltViewModel(assistedFactory = ServersViewModel.Factory::class)
class ServersViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    paths: LauncherPaths,
    private val pinger: ServerListPing,
    private val launcher: LaunchController,
    private val edits: ContentEdits,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ServersViewModel
    }

    private val dat = ServersDat(paths.gameDir(instanceId))
    private val writes = Mutex()
    private val _state = MutableStateFlow(ServersUiState())
    val state: StateFlow<ServersUiState> = _state.asStateFlow()
    private val _events = Channel<ServersEvent>(Channel.BUFFERED)
    val events: Flow<ServersEvent> = _events.receiveAsFlow()

    /** Fresh icons from pings, stored with the next edit the user makes rather than in a write of their own. */
    private val icons = mutableMapOf<String, String>()
    private val gate = PingGate(::startPing)
    private var nextId = 1L

    private fun assignIds(oldEntries: List<ServerEntry>, oldIds: List<Long>, nextEntries: List<ServerEntry>): List<Long> {
        val buckets = HashMap<Pair<String, String>, ArrayDeque<Long>>()
        oldEntries.forEachIndexed { i, entry ->
            val id = oldIds.getOrNull(i) ?: return@forEachIndexed
            buckets.getOrPut(entry.address to entry.name) { ArrayDeque() }.addLast(id)
        }
        return nextEntries.map { entry ->
            buckets[entry.address to entry.name]?.removeFirstOrNull() ?: nextId++
        }
    }

    init {
        refresh()
    }

    /** Re-reads servers.dat, which the game rewrites while it runs, and pings the servers that were on screen again. */
    fun refresh() {
        viewModelScope.launch {
            val instance = instances.get(instanceId)
            val name = instance?.name.orEmpty()
            val canJoin = instance == null || LaunchArgs.canJoinServer(instance.minecraftVersion)
            val list = withContext(io) { runCatching { dat.read() }.getOrDefault(emptyList()) }.filterNot { it.hidden }
            val seen = _state.value.pings.keys
            _state.update {
                it.copy(
                    loading = false,
                    instanceName = name,
                    canJoin = canJoin,
                    servers = list,
                    serverIds = assignIds(it.servers, it.serverIds, list),
                    pings = emptyMap(),
                )
            }
            gate.retain(list.map { it.address }.toSet())
            list.map { it.address }.distinct().filter { it in seen }.forEach(gate::request)
        }
    }

    /** Rows call this when they come on screen, so only servers the user sees are contacted, once per page visit. */
    fun onShown(address: String) {
        if (address !in _state.value.pings) gate.request(address)
    }

    /** The screen says when it is resumed; pings wait while it is not. */
    fun setVisible(visible: Boolean) = gate.setVisible(visible)

    fun join(entry: ServerEntry) = launcher.play(instanceId, quickPlay = QuickPlay.Server(entry.address))

    fun add(name: String, address: String, acceptTextures: Boolean?) {
        save(ServerEdits.add(ServerEntry(name.trim(), address.trim(), acceptTextures = acceptTextures)))
    }

    fun update(index: Int, name: String, address: String, acceptTextures: Boolean?) {
        val list = _state.value.servers
        val old = list.getOrNull(index) ?: return
        val changedAddress = old.address != address.trim()
        val new = old.copy(name = name.trim(), address = address.trim(), acceptTextures = acceptTextures, iconBase64 = old.iconBase64.takeUnless { changedAddress })
        val oldId = _state.value.serverIds.getOrNull(index)
        save(ServerEdits.replace(ServerEdits.ref(list, index), new))
        if (oldId != null) {
            _state.update { cur ->
                if (oldId in cur.serverIds || cur.servers.getOrNull(index) != new) cur
                else cur.copy(serverIds = cur.serverIds.toMutableList().also { it[index] = oldId })
            }
        }
    }

    private var lastDelete: List<Pair<Int, ServerEntry>> = emptyList()
    private val _undo = MutableStateFlow<ServersEvent.Deleted?>(null)

    /** The delete whose Undo is showing; held here so the snackbar comes back after a rotation. */
    val pendingUndo: StateFlow<ServersEvent.Deleted?> = _undo.asStateFlow()

    /** Removes the servers at [indices] at once; [undoDelete] puts them back until the next delete. */
    fun delete(indices: Set<Int>) {
        val list = _state.value.servers
        val gone = indices.sorted().filter { it in list.indices }.map { it to list[it] }
        if (gone.isEmpty()) return
        save(ServerEdits.remove(gone.map { ServerEdits.ref(list, it.first) })) {
            lastDelete = gone
            _undo.value = ServersEvent.Deleted(gone.map { (_, e) -> e.name.ifBlank { e.address } })
        }
    }

    fun undoDelete() {
        _undo.value = null
        if (lastDelete.isEmpty()) return
        save(ServerEdits.restore(lastDelete))
        lastDelete = emptyList()
    }

    fun dismissUndo() {
        _undo.value = null
    }

    fun move(from: Int, to: Int) {
        val list = _state.value.servers
        if (from !in list.indices || to !in list.indices || from == to) return
        save(ServerEdits.move(ServerEdits.ref(list, from), to))
    }

    /**
     * Applies [edit] to the list on screen at once, then to servers.dat as it is on disk when the write runs.
     * Refused while this instance's game runs, since the game rewrites the file when it quits; the list is then
     * read back from the file.
     */
    private fun save(edit: (List<ServerEntry>) -> List<ServerEntry>, onSuccess: (suspend () -> Unit)? = null) {
        _state.update { cur ->
            val updated = edit(cur.servers)
            cur.copy(servers = updated, serverIds = assignIds(cur.servers, cur.serverIds, updated))
        }
        gate.retain(_state.value.servers.map { it.address }.toSet())
        viewModelScope.launch {
            try {
                writes.withLock {
                    val withIcons = ServerEdits.icons(icons.toMap())
                    edits.edit(instanceId, EditKind.SERVERS) { withContext(io) { dat.update { withIcons(edit(it)) } } }
                }
                onSuccess?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstanceBusyException) {
                _events.send(ServersEvent.Busy(e.gameRunning))
                refresh()
            } catch (e: Exception) {
                _events.send(ServersEvent.SaveFailed)
                refresh()
            }
        }
    }

    private fun startPing(address: String): Job {
        _state.update { it.copy(pings = it.pings + (address to Ping.Pinging)) }
        return viewModelScope.launch {
            try {
                val result = try {
                    Ping.Ok(pinger.ping(address))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Ping.Failed
                }
                _state.update { it.copy(pings = it.pings + (address to result)) }
                val png = (result as? Ping.Ok)?.status?.favicon
                if (png != null && ServerIcon.fits(png)) icons[address] = Base64.getEncoder().encodeToString(png)
            } finally {
                gate.finished(address, coroutineContext.job)
            }
        }
    }
}
