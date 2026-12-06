package com.phonelauncher.app.ui.settings.java

import com.phonelauncher.app.domain.ProgressThrottle
import com.phonelauncher.app.domain.finished
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.guessJavaMajor
import com.phonelauncher.app.domain.requestedJavaMajor
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.RuntimeDownload
import com.phonelauncher.core.model.RuntimeInUseException
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [usedBy]: names of the instances that launch with this runtime. */
data class InstalledJava(val major: Int, val sizeBytes: Long, val usedBy: List<String> = emptyList())

data class JavaDownload(val major: Int, val sizeBytes: Long, val done: Long? = null, val total: Long? = null)

data class JavaUiState(
    val loading: Boolean = true,
    val installed: List<InstalledJava> = emptyList(),
    val downloads: List<JavaDownload> = emptyList(),
    /** A download or remove holds the runtimes, so Remove waits. */
    val busy: Boolean = false,
    /** The runtime this page is removing now. */
    val removing: Int? = null,
)

sealed interface JavaEvent {
    data class Removed(val major: Int) : JavaEvent
    data class RemoveFailed(val major: Int) : JavaEvent
    data object InUse : JavaEvent
    data class DownloadFailed(val major: Int) : JavaEvent
}

@HiltViewModel
class JavaViewModel @Inject constructor(
    private val engine: Engine,
    instances: InstanceRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    private class Listing(val installed: List<InstalledJava>, val downloads: List<RuntimeDownload>)

    private val listing = MutableStateFlow<Listing?>(null)
    private val progress = MutableStateFlow<Map<Int, Pair<Long, Long>>>(emptyMap())
    private val removing = MutableStateFlow<Int?>(null)

    /** Instance names by the runtime major each launches with, recomputed whenever instances or installed runtimes change. */
    private val users: Flow<Map<Int, List<String>>> = combine(
        instances.instances().catch { emit(emptyList()) }.onStart { emit(emptyList()) },
        listing,
    ) { list, l ->
        if (l == null) return@combine emptyMap()
        list.mapNotNull { i ->
            val wanted = requestedJavaMajor(i) ?: guessJavaMajor(i.minecraftVersion)
            engine.runtimeFor(wanted)?.majorVersion?.let { it to i.name }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, names) -> names.sortedWith(String.CASE_INSENSITIVE_ORDER) }
    }.catch { emit(emptyMap()) }

    val state: StateFlow<JavaUiState> = combine(listing, progress, users, engine.runtimesBusy, removing) { l, running, used, busy, gone ->
        if (l == null) return@combine JavaUiState()
        val have = l.installed.map { it.major }.toSet()
        JavaUiState(
            loading = false,
            installed = l.installed.map { it.copy(usedBy = used[it.major].orEmpty()) },
            downloads = l.downloads.filter { it.major !in have }.map {
                val p = running[it.major]
                JavaDownload(it.major, it.sizeBytes, p?.first, p?.second?.takeIf { t -> t > 0 })
            },
            busy = busy || running.isNotEmpty(),
            removing = gone,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, JavaUiState())
    private val _events = Channel<JavaEvent>(Channel.BUFFERED)
    val events: Flow<JavaEvent> = _events.receiveAsFlow()
    private val reloadSeq = AtomicLong(0)
    @Volatile private var reloading: Job? = null

    init {
        reload()
    }

    /** Ignored while a download or another remove runs, so taps don't pile up behind the lock. */
    fun remove(major: Int) {
        val s = state.value
        if (s.busy || s.removing != null || !removing.compareAndSet(null, major)) return
        viewModelScope.launch {
            try {
                val event = try {
                    if (withContext(io) { engine.removeRuntime(major) }) JavaEvent.Removed(major) else JavaEvent.RemoveFailed(major)
                } catch (e: RuntimeInUseException) {
                    JavaEvent.InUse
                } catch (e: IOException) {
                    JavaEvent.RemoveFailed(major)
                }
                _events.send(event)
                reloadAndAwait()
            } finally {
                removing.value = null
            }
        }
    }

    fun download(major: Int) {
        if (major in progress.value) return
        progress.update { it + (major to (0L to 0L)) }
        viewModelScope.launch {
            try {
                try {
                    val throttle = ProgressThrottle()
                    engine.installRuntime(major) { done, total ->
                        if (throttle.pass(finished(done, total))) progress.update { if (major in it) it + (major to (done to total)) else it }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _events.send(JavaEvent.DownloadFailed(major))
                }
                reloadAndAwait()
            } finally {
                progress.update { it - major }
            }
        }
    }

    /** The newest reload wins: an older one still reading the disk is cancelled, so it can't put back a removed runtime. */
    private fun reload(): Job {
        val seq = reloadSeq.incrementAndGet()
        val prev = reloading
        val job = viewModelScope.launch {
            val result = withContext(io) {
                Listing(
                    engine.runtimes().map { InstalledJava(it.majorVersion, engine.runtimeSizeBytes(it)) }.sortedBy { it.major },
                    engine.runtimeDownloads(),
                )
            }
            if (reloadSeq.get() == seq) listing.value = result
        }
        reloading = job
        prev?.cancel()
        return job
    }

    /** Waits until the latest reload finishes, even if a concurrent download replaces this reload job. */
    private suspend fun reloadAndAwait() {
        var job = reload()
        while (true) {
            job.join()
            val latest = reloading
            if (latest == null || latest === job) break
            job = latest
        }
    }
}
