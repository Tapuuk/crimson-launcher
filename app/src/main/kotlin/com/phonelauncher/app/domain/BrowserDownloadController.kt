package com.phonelauncher.app.domain

import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.net.BrowserFetched
import com.phonelauncher.core.net.BrowserFetcher
import com.phonelauncher.core.net.BrowserRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject

/** What the in-app browser's page handed over for a download: the address, and what the WebView knew about it. */
data class CaughtDownload(val url: String, val userAgent: String?, val cookies: String?, val referer: String?, val contentDisposition: String? = null)

sealed interface BrowserProblem {
    /** The file is not the one the pack names. */
    data class Mismatch(val fileName: String, val detail: String) : BrowserProblem
    data class Failed(val message: String?) : BrowserProblem
}

/** [PICK]: the launcher couldn't fetch the file, so the player saves it in another browser and picks it. */
enum class BrowserPhase { PAGE, FETCHING, PICK, CHECKING }

/** A file the player picked: its shown name and a way to read it, both called off the main thread. Null from [open] when it can't be read. */
class PickedFile(val name: () -> String?, val open: () -> InputStream?)

/** The in-app browser's progress through [files]: [index] is the one on screen. */
data class BrowserRun(
    val instanceId: String,
    val files: List<BrowserFile>,
    val index: Int = 0,
    val phase: BrowserPhase = BrowserPhase.PAGE,
    val progress: Float? = null,
    val problem: BrowserProblem? = null,
    /** Bumped to load the page again. */
    val reload: Int = 0,
) {
    val current: BrowserFile? get() = files.getOrNull(index)
}

/** What a finished run leaves: the pack paths now in the instance and the install scan's report after them. */
data class BrowserOutcome(val fetched: Set<String>, val report: ScanReport?)

/**
 * Takes a list of browser-only pack files one by one: the page of each loads in the WebView, whatever download it catches is fetched
 * with the WebView's cookies and user agent, checked against the pack's hash or name, put in the instance, and the next file follows.
 * When the launcher can't fetch it, the player saves it in another browser and picks it, and the same check applies.
 * The install scan at the end runs with the instance locked, so Play waits for it.
 */
class BrowserDownloadController internal constructor(
    private val fetch: suspend (BrowserRequest, File, (Long, Long?) -> Unit) -> BrowserFetched,
    private val installer: ModInstaller,
    private val paths: LauncherPaths,
    private val instances: InstanceRepository,
    private val rescan: suspend (Instance, ModpackPlan, Set<String>) -> ScanReport,
    private val io: CoroutineDispatcher,
    private val lock: suspend (String, suspend () -> ScanReport?) -> ScanReport?,
) {
    @Inject constructor(
        fetcher: BrowserFetcher,
        installer: ModInstaller,
        paths: LauncherPaths,
        instances: InstanceRepository,
        scan: InstallScan,
        @IoDispatcher io: CoroutineDispatcher,
        edits: ContentEdits,
    ) : this(
        { request, into, progress -> fetcher.fetch(request, into, onProgress = progress) }, installer, paths, instances,
        { i, p, s -> scan.run(i, p, s) }, io, { id, block -> edits.install(id, block) },
    )

    private val _run = MutableStateFlow<BrowserRun?>(null)
    val run: StateFlow<BrowserRun?> = _run.asStateFlow()

    private var scope: CoroutineScope? = null
    private var plan: ModpackPlan? = null
    private var skipped: Set<String> = emptySet()
    private var onFinished: (BrowserOutcome) -> Unit = {}
    private val fetched = LinkedHashSet<String>()
    private var job: Job? = null

    fun start(scope: CoroutineScope, instanceId: String, plan: ModpackPlan, skipped: Set<String>, files: List<BrowserFile>, onFinished: (BrowserOutcome) -> Unit) {
        if (files.isEmpty()) return
        stop()
        this.scope = scope
        this.plan = plan
        this.skipped = skipped
        this.onFinished = onFinished
        fetched.clear()
        _run.value = BrowserRun(instanceId, files)
    }

    /** The page leaves the run where it is; what was fetched stays in the instance. */
    fun stop() {
        job?.cancel()
        _run.value = null
    }

    fun skip() {
        val run = _run.value ?: return
        if (run.phase == BrowserPhase.CHECKING) return
        job?.cancel()
        advance(run)
    }

    fun retry() {
        job?.cancel()
        _run.update { it?.copy(problem = null, phase = BrowserPhase.PAGE, progress = null, reload = it.reload + 1) }
    }

    /** Called from the WebView's download listener and from its address check, on any thread. */
    fun onCaught(caught: CaughtDownload) {
        val run = _run.value ?: return
        val file = run.current ?: return
        if (run.phase != BrowserPhase.PAGE) return
        _run.value = run.copy(phase = BrowserPhase.FETCHING, progress = null, problem = null)
        job = scope?.launch {
            val cache = File(paths.cacheDir, "browser/${UUID.randomUUID()}").apply { withContext(io) { mkdirs() } }
            try {
                val throttle = ProgressThrottle()
                val got = try {
                    fetch(
                        BrowserRequest(caught.url, caught.userAgent, caught.cookies, caught.referer),
                        File(cache, safeName(file.fileName)),
                    ) { done, total -> if (throttle.pass(finished(done, total))) _run.update { r -> if (r?.index == run.index) r.copy(progress = total?.let { done / it.toFloat() }) else r } }
                } catch (e: IOException) {
                    _run.update { r -> if (r?.index == run.index) r.copy(problem = null, phase = BrowserPhase.PICK, progress = null) else r }
                    return@launch
                }
                val offered = listOfNotNull(com.phonelauncher.core.net.dispositionNameOf(caught.contentDisposition)) + got.offeredNames
                placeOrFail(run, file, got.file, offered)
            } finally {
                withContext(NonCancellable + io) { cache.deleteRecursively() }
            }
        }
    }

    /**
     * Takes the file the player picked after saving it in another browser. A null [picked] is a cancelled picker and changes nothing.
     * A copy saved twice, `name (1).jar`, counts as the pack's name.
     */
    fun onPicked(picked: PickedFile?) {
        picked ?: return
        val run = _run.value ?: return
        val file = run.current ?: return
        if (run.phase != BrowserPhase.PICK) return
        _run.value = run.copy(phase = BrowserPhase.FETCHING, progress = null, problem = null)
        job = scope?.launch {
            val cache = File(paths.cacheDir, "browser/${UUID.randomUUID()}").apply { withContext(io) { mkdirs() } }
            val copy = File(cache, safeName(file.fileName))
            try {
                val name = try {
                    withContext(io) {
                        val input = picked.open() ?: throw IOException("The file can't be read")
                        input.use { from -> copy.outputStream().use { from.copyTo(it) } }
                        runCatching { picked.name() }.getOrNull()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setProblem(run, BrowserProblem.Failed(e.message), BrowserPhase.PICK)
                    return@launch
                }
                val offered = listOfNotNull(name?.let { if (BrowserCheck.savedCopyOf(it, file.fileName)) file.fileName else it })
                placeOrFail(run, file, copy, offered, BrowserPhase.PICK)
            } finally {
                withContext(NonCancellable + io) { cache.deleteRecursively() }
            }
        }
    }

    private suspend fun placeOrFail(run: BrowserRun, file: BrowserFile, downloaded: File, offered: List<String>, retryPhase: BrowserPhase = BrowserPhase.PAGE) {
        try {
            place(run, file, downloaded, offered, retryPhase)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setProblem(run, BrowserProblem.Failed(e.message), retryPhase)
        }
    }

    private suspend fun place(run: BrowserRun, file: BrowserFile, downloaded: File, offered: List<String>, retryPhase: BrowserPhase) {
        val check = withContext(io) { BrowserCheck.verify(downloaded, file, offered) }
        when (check) {
            is FileCheck.Ok -> {
                val instance = instances.get(run.instanceId) ?: throw IOException("The instance is gone")
                val type = file.installerType
                if (type != null) {
                    installer.install(downloaded, file.meta.copy(source = ModSource.BROWSER, sha1 = check.sha1, projectType = type, fileName = file.fileName, browserUrl = null), instance)
                } else {
                    val target = BrowserFiles.target(paths.gameDir(run.instanceId), file) ?: throw IOException("${file.path} leaves the game folder")
                    withContext(io) {
                        target.parentFile?.mkdirs()
                        if (!downloaded.renameTo(target)) {
                            downloaded.copyTo(target, overwrite = true)
                            downloaded.delete()
                        }
                    }
                }
                fetched += file.path
                advance(run)
            }
            is FileCheck.HashMismatch -> {
                withContext(io) { downloaded.delete() }
                setProblem(run, BrowserProblem.Mismatch(file.fileName, "${check.algorithm} ${check.actual}, the pack says ${check.expected}"), retryPhase)
            }
            is FileCheck.NameMismatch -> {
                withContext(io) { downloaded.delete() }
                setProblem(run, BrowserProblem.Mismatch(file.fileName, check.offered.firstOrNull() ?: "no name"), retryPhase)
            }
        }
    }

    private fun setProblem(run: BrowserRun, problem: BrowserProblem, phase: BrowserPhase = BrowserPhase.PAGE) =
        _run.update { r -> if (r?.index == run.index) r.copy(problem = problem, phase = phase, progress = null) else r }

    private fun advance(run: BrowserRun) {
        val next = run.index + 1
        if (next < run.files.size) {
            _run.value = run.copy(index = next, phase = BrowserPhase.PAGE, progress = null, problem = null, reload = run.reload + 1)
            return
        }
        _run.value = run.copy(phase = BrowserPhase.CHECKING, progress = null, problem = null)
        scope?.launch {
            val report = try {
                val plan = plan
                if (plan == null) null else lock(run.instanceId) { instances.get(run.instanceId)?.let { rescan(it, plan, skipped) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _run.value = null
            onFinished(BrowserOutcome(fetched.toSet(), report))
        }
    }

    private fun safeName(name: String) = name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "download" }
}
