package com.phonelauncher.app.ui.logs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.di.ShareDir
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.sessions.CRASH_EXITS
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.ShareRedaction
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.engine.exit.SessionScrubber
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.phonelauncher.app.ui.instance.pages.FolderRef
import java.io.File
import java.io.IOException
import javax.inject.Inject

sealed interface LogEvent {
    data class ShareReady(val file: File) : LogEvent
    data class CopyReady(val text: String) : LogEvent
    data object TooLongToCopy : LogEvent
    data object Failed : LogEvent
    data class Deleted(val name: String) : LogEvent
    data class DeletedAll(val count: Int) : LogEvent
}

/** Copy and share hand out the log with the accounts' token, ids and player names taken out. */
class LogExport @Inject constructor(
    private val accounts: AccountManager,
    @param:ShareDir private val shareDir: File,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun text(lines: List<LogLine>): String = withContext(io) {
        val redactor = redactor()
        buildString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                append(redactor.redact(line.text))
            }
        }
    }

    suspend fun file(name: String, lines: List<LogLine>): File = withContext(io) {
        val redactor = redactor()
        val file = File(shareDir.apply { mkdirs() }, LogFiles.shareName(name))
        file.bufferedWriter().use { w -> lines.forEach { w.write(redactor.redact(it.text)); w.write("\n") } }
        file
    }

    private suspend fun redactor(): LogRedactor = LogRedactor(secrets(), BuildConfig.APPLICATION_ID, keepPlayerName = false)

    /** The cleaning a shared log gets, for the text files of a shared session. */
    suspend fun sessionRedaction(): ShareRedaction {
        val secrets = secrets()
        return ShareRedaction(secrets, LogRedactor(secrets, BuildConfig.APPLICATION_ID, keepPlayerName = false)::redact)
    }

    /** The signed-in accounts' token, uuids, xuid, account id and player name, each with the label that replaces it. */
    suspend fun secrets(): Map<String, String> {
        val secrets = LinkedHashMap<String, String>()
        for (a in accounts.accounts.first()) {
            accounts.storedAccessToken(a.id)?.takeIf { it.length >= 8 }?.let { secrets[it] = SessionScrubber.TOKEN_LABEL }
            a.uuid.takeIf { it.length == 32 }?.let { u ->
                secrets[u] = "<uuid>"
                secrets["${u.substring(0, 8)}-${u.substring(8, 12)}-${u.substring(12, 16)}-${u.substring(16, 20)}-${u.substring(20)}"] = "<uuid>"
            }
            a.xuid?.takeIf { it.length >= 5 }?.let { secrets[it] = "<xuid>" }
            a.id.takeIf { it.length >= 5 }?.let { secrets.putIfAbsent(it, "<account id>") }
            secrets[a.username] = LogRedactor.PLAYER
        }
        return secrets
    }
}

/** Instance name for the page subtitle, plus the busy flag and events of Copy all, Share log and Delete, and Upload log. */
abstract class LogPageViewModel(
    instanceId: String,
    instances: InstanceRepository,
    private val export: LogExport,
    uploader: LogUploader,
) : ViewModel() {
    val instanceName: StateFlow<String?> = flow { emit(instances.get(instanceId)?.name) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    protected val eventChannel = Channel<LogEvent>(Channel.BUFFERED)
    val events: Flow<LogEvent> = eventChannel.receiveAsFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val upload = LogUploadFlow(viewModelScope, uploader) { uploadLines().map { it.text } }

    protected open suspend fun uploadLines(): List<LogLine> = emptyList()

    fun copyLine(line: LogLine) = copyLines(listOf(line))

    protected fun copyLines(lines: List<LogLine>) = copyLines { lines }

    protected fun copyLines(load: suspend () -> List<LogLine>) = exporting { LogEvent.CopyReady(export.text(load())) }

    protected fun shareLines(name: String, lines: List<LogLine>) = shareLines(name) { lines }

    protected fun shareLines(name: String, load: suspend () -> List<LogLine>) = exporting { LogEvent.ShareReady(export.file(name, load())) }

    private fun exporting(block: suspend () -> LogEvent) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            val e = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                LogEvent.Failed
            }
            _busy.value = false
            eventChannel.send(e)
        }
    }
}

data class LiveLog(
    val loading: Boolean = true,
    val lines: List<LogLine> = emptyList(),
    val running: Boolean = false,
    /** Start of the session shown, or null when the instance has none. */
    val sessionStartedAtEpochMs: Long? = null,
    /** The session shown, when it ended in a crash; the page links to its crash screen. */
    val crashedSessionDir: String? = null,
)

fun LaunchState.runs(instanceId: String) = when (this) {
    is LaunchState.Working -> this.instanceId == instanceId
    is LaunchState.Playing -> this.instanceId == instanceId
    is LaunchState.NoPicture -> this.instanceId == instanceId
    is LaunchState.Hung -> this.instanceId == instanceId
    else -> false
}

/** logs/ and crash-reports/, in that order. */
fun logFolders(paths: LauncherPaths, instanceId: String): List<FolderRef> =
    LogFiles.FOLDERS.map { FolderRef(paths.instancesDir, File(paths.gameDir(instanceId), it)) }

@HiltViewModel(assistedFactory = MinecraftLogViewModel.Factory::class)
class MinecraftLogViewModel @AssistedInject constructor(
    @Assisted("instanceId") val instanceId: String,
    @Assisted("sessionDir") private val pinnedSession: String?,
    instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val sessions: SessionStore,
    launch: LaunchController,
    export: LogExport,
    uploader: LogUploader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : LogPageViewModel(instanceId, instances, export, uploader) {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("instanceId") instanceId: String, @Assisted("sessionDir") sessionDir: String?): MinecraftLogViewModel
    }

    val folders = logFolders(paths, instanceId)

    private val running: StateFlow<Boolean> = launch.state.map { it.runs(instanceId) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val buffer = LogBuffer()
    private var dir: File? = null
    private var tail: LogTail? = null
    private var wasRunning = false
    private var exitSettled = false
    private var shown = LiveLog()
    /** The last read stopped at its size limit, so the next one starts right away. */
    private var behind = false

    /**
     * Polls the newest session's game output (the engine writes it as the game runs), switching to a new
     * session when a launch starts one. Once the game is gone the file is read again from the start, because
     * the engine rewrites it as plain text when the game exits. It polls only while the page is shown; the
     * tail keeps its place, so coming back reads just what was added meanwhile.
     */
    val live: StateFlow<LiveLog> = flow {
        while (true) {
            poll()?.let { emit(it) }
            delay(if (behind) 0L else if (running.value) LIVE_POLL_MS else IDLE_POLL_MS)
        }
    }.flowOn(io).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveLog())

    fun copy() = copyLines(live.value.lines)

    fun share() = shareLines("${instanceName.value ?: "minecraft"}-latest.log", live.value.lines)

    override suspend fun uploadLines() = live.value.lines

    private suspend fun poll(): LiveLog? {
        val isRunning = running.value
        val target = pinnedSession?.let(::File) ?: newestSession()
        var changed = false
        if (target != dir || (wasRunning && !isRunning)) {
            dir = target
            tail = target?.let { LogTail(File(it, SessionFiles.GAME_OUTPUT)) }
            buffer.clear()
            exitSettled = false
            shown = LiveLog(
                loading = target != null,
                running = isRunning,
                sessionStartedAtEpochMs = target?.let(::startedAt),
                crashedSessionDir = target?.takeIf { !isRunning }?.let { crashed(it) },
            )
            changed = true
        }
        wasRunning = isRunning
        if (target != null && !isRunning && shown.crashedSessionDir == null && !exitSettled) {
            val crash = crashed(target)
            if (crash != null) {
                shown = shown.copy(crashedSessionDir = crash)
                changed = true
            }
        }
        val batch = runCatching { tail?.read(flushPartial = !isRunning) }.getOrNull()
        behind = batch?.more == true
        if (batch != null && (batch.reset || batch.lines.isNotEmpty()) || shown.loading || shown.running != isRunning) {
            if (batch?.reset == true) buffer.clear()
            batch?.lines?.let(buffer::add)
            shown = shown.copy(loading = false, lines = buffer.snapshot(), running = isRunning)
            changed = true
        }
        return shown.takeIf { changed }
    }

    private fun newestSession(): File? =
        paths.sessionsDir(instanceId).listFiles()?.filter(SessionFiles::isSessionDir)?.maxByOrNull { it.name }

    private suspend fun crashed(dir: File): String? = runCatching {
        val summary = sessions.sessions(instanceId).first().firstOrNull { File(it.dirPath) == dir }
        val exit = summary?.exit ?: return@runCatching null
        exitSettled = true
        summary.dirPath.takeIf { exit.reason in CRASH_EXITS }
    }.getOrNull()

    private fun startedAt(dir: File): Long =
        runCatching { java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).parse(dir.name.take(15))?.time }.getOrNull()
            ?: dir.lastModified()

    private companion object {
        const val LIVE_POLL_MS = 250L
        const val IDLE_POLL_MS = 1000L
    }
}

data class OtherLogs(val loading: Boolean = true, val files: List<LogFiles.Entry> = emptyList(), val protectedPath: String? = null)

@HiltViewModel(assistedFactory = OtherLogsViewModel.Factory::class)
class OtherLogsViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val launch: LaunchController,
    export: LogExport,
    uploader: LogUploader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : LogPageViewModel(instanceId, instances, export, uploader) {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): OtherLogsViewModel
    }

    val folders = logFolders(paths, instanceId)

    private val files = MutableStateFlow<List<LogFiles.Entry>?>(null)
    val state: StateFlow<OtherLogs> = combine(files, launch.state) { list, ls ->
        val keep = if (ls.runs(instanceId)) LogFiles.LATEST else null
        if (list == null) OtherLogs(loading = true, protectedPath = keep)
        else OtherLogs(loading = false, files = list, protectedPath = keep)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OtherLogs())

    fun refresh() {
        viewModelScope.launch(io) {
            files.value = runCatching { LogFiles.list(paths.gameDir(instanceId)) }.getOrDefault(emptyList())
        }
    }

    fun delete(entry: LogFiles.Entry) {
        viewModelScope.launch(io) {
            if (launch.state.value.runs(instanceId) && entry.path == LogFiles.LATEST) {
                eventChannel.send(LogEvent.Failed)
                return@launch
            }
            val file = LogFiles.resolve(paths.gameDir(instanceId), entry.path)
            eventChannel.send(if (file != null && file.delete()) LogEvent.Deleted(entry.name) else LogEvent.Failed)
            refresh()
        }
    }

    /** Leaves the running game's latest.log alone; the game is still writing it. */
    fun deleteAll() {
        viewModelScope.launch(io) {
            val game = paths.gameDir(instanceId)
            val keep = if (launch.state.value.runs(instanceId)) LogFiles.LATEST else null
            val count = LogFiles.list(game).filter { it.path != keep }.count { LogFiles.resolve(game, it.path)?.delete() == true }
            eventChannel.send(LogEvent.DeletedAll(count))
            refresh()
        }
    }
}

data class LogFileUi(val loading: Boolean = true, val error: Boolean = false, val name: String = "", val lines: List<LogLine> = emptyList())

@HiltViewModel(assistedFactory = LogFileViewModel.Factory::class)
class LogFileViewModel @AssistedInject constructor(
    @Assisted("instanceId") val instanceId: String,
    @Assisted("path") private val path: String,
    instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val launch: LaunchController,
    export: LogExport,
    uploader: LogUploader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : LogPageViewModel(instanceId, instances, export, uploader) {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("instanceId") instanceId: String, @Assisted("path") path: String): LogFileViewModel
    }

    private val _state = MutableStateFlow(LogFileUi(name = path.substringAfterLast('/')))
    val state: StateFlow<LogFileUi> = _state.asStateFlow()

    /** False while the game runs and still writes this file. */
    val canDelete: StateFlow<Boolean> = launch.state.map { deletable(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, deletable(launch.state.value))

    private fun deletable(ls: LaunchState) = !(path == LogFiles.LATEST && ls.runs(instanceId))

    init {
        load()
    }

    fun load() {
        viewModelScope.launch(io) {
            _state.update { it.copy(loading = true, error = false) }
            val lines = try {
                LogFiles.resolve(paths.gameDir(instanceId), path)?.let { LogFiles.read(it) }
            } catch (e: IOException) {
                null
            }
            _state.update { it.copy(loading = false, error = lines == null, lines = lines.orEmpty()) }
        }
    }

    fun delete() {
        viewModelScope.launch(io) {
            if (!deletable(launch.state.value)) {
                eventChannel.send(LogEvent.Failed)
                return@launch
            }
            val file = LogFiles.resolve(paths.gameDir(instanceId), path)
            eventChannel.send(if (file != null && file.delete()) LogEvent.Deleted(file.name) else LogEvent.Failed)
        }
    }

    fun copy() = copyLines(_state.value.lines)

    fun share() = shareLines(_state.value.name, _state.value.lines)

    override suspend fun uploadLines() = _state.value.lines
}
