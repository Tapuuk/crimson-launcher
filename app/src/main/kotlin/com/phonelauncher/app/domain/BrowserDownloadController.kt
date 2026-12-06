package com.phonelauncher.app.domain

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/** What the in-app browser's page handed over for a download: the address, and what the WebView knew about it. */
data class CaughtDownload(val url: String, val userAgent: String?, val cookies: String?, val referer: String?, val contentDisposition: String? = null)

sealed interface BrowserProblem {
    /** The file is not the one the pack names. */
    data class Mismatch(val fileName: String, val detail: String) : BrowserProblem
    data class Failed(val message: String?) : BrowserProblem
}

enum class BrowserPhase { PAGE, FETCHING, WATCHING, CHECKING }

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
 * When the launcher can't fetch it, it also watches the public Downloads folder for ten minutes for the file saved from another browser.
 */
class BrowserDownloadController internal constructor(
    private val fetch: suspend (BrowserRequest, File, (Long, Long?) -> Unit) -> BrowserFetched,
    private val installer: ModInstaller,
    private val paths: LauncherPaths,
    private val instances: InstanceRepository,
    private val rescan: suspend (Instance, ModpackPlan, Set<String>) -> ScanReport,
    private val io: CoroutineDispatcher,
) {
    @Inject constructor(
        fetcher: BrowserFetcher,
        installer: ModInstaller,
        paths: LauncherPaths,
        instances: InstanceRepository,
        scan: InstallScan,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this({ request, into, progress -> fetcher.fetch(request, into, onProgress = progress) }, installer, paths, instances, { i, p, s -> scan.run(i, p, s) }, io)

    private val _run = MutableStateFlow<BrowserRun?>(null)
    val run: StateFlow<BrowserRun?> = _run.asStateFlow()

    /** The public Downloads folder; replaced in tests. */
    var downloadsDir: () -> File = { android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS) }
    var watchPollMs = 3_000L
    var watchMs = DownloadsMatch.WATCH_MS

    private var scope: CoroutineScope? = null
    private var plan: ModpackPlan? = null
    private var skipped: Set<String> = emptySet()
    private var onFinished: (BrowserOutcome) -> Unit = {}
    private val fetched = LinkedHashSet<String>()
    private var job: Job? = null
    private var watch: Job? = null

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
        watch?.cancel()
        _run.value = null
    }

    fun skip() {
        val run = _run.value ?: return
        if (run.phase == BrowserPhase.CHECKING) return
        job?.cancel()
        watch?.cancel()
        advance(run)
    }

    fun retry() {
        watch?.cancel()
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
                val got = try {
                    fetch(
                        BrowserRequest(caught.url, caught.userAgent, caught.cookies, caught.referer),
                        File(cache, safeName(file.fileName)),
                    ) { done, total -> _run.update { r -> if (r?.index == run.index) r.copy(progress = total?.let { done / it.toFloat() }) else r } }
                } catch (e: IOException) {
                    _run.update { r -> if (r?.index == run.index) r.copy(problem = BrowserProblem.Failed(e.message), phase = BrowserPhase.WATCHING, progress = null) else r }
                    watchDownloads(run, file)
                    return@launch
                }
                val offered = listOfNotNull(com.phonelauncher.core.net.dispositionNameOf(caught.contentDisposition)) + got.offeredNames
                placeOrFail(run, file, got.file, offered)
            } finally {
                withContext(NonCancellable + io) { cache.deleteRecursively() }
            }
        }
    }

    private suspend fun placeOrFail(run: BrowserRun, file: BrowserFile, downloaded: File, offered: List<String>): Boolean = try {
        place(run, file, downloaded, offered)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        setProblem(run, BrowserProblem.Failed(e.message))
        false
    }

    private suspend fun place(run: BrowserRun, file: BrowserFile, downloaded: File, offered: List<String>) {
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
                setProblem(run, BrowserProblem.Mismatch(file.fileName, "${check.algorithm} ${check.actual}, the pack says ${check.expected}"))
            }
            is FileCheck.NameMismatch -> {
                withContext(io) { downloaded.delete() }
                setProblem(run, BrowserProblem.Mismatch(file.fileName, check.offered.firstOrNull() ?: "no name"))
            }
        }
    }

    private fun setProblem(run: BrowserRun, problem: BrowserProblem) =
        _run.update { r -> if (r?.index == run.index) r.copy(problem = problem, phase = BrowserPhase.PAGE, progress = null) else r }

    private fun watchDownloads(run: BrowserRun, file: BrowserFile) {
        val since = System.currentTimeMillis()
        watch?.cancel()
        watch = scope?.launch {
            val deadline = since + watchMs
            while (System.currentTimeMillis() < deadline) {
                delay(watchPollMs)
                val found = withContext(io) { DownloadsMatch.find(downloadsDir().listFiles().orEmpty().toList(), file, since) } ?: continue
                val cache = File(paths.cacheDir, "browser/${UUID.randomUUID()}").apply { withContext(io) { mkdirs() } }
                val copy = File(cache, safeName(file.fileName))
                try {
                    val copied = try {
                        withContext(io) { found.copyTo(copy, overwrite = true) }
                        true
                    } catch (e: IOException) {
                        setProblem(run, BrowserProblem.Failed(e.message))
                        false
                    }
                    if (copied && placeOrFail(run, file, copy, listOf(found.name, file.fileName)) && file.path in fetched) withContext(io) { found.delete() }
                    return@launch
                } finally {
                    withContext(NonCancellable + io) { cache.deleteRecursively() }
                }
            }
            _run.update { r -> if (r?.index == run.index) r.copy(phase = BrowserPhase.PAGE) else r }
        }
    }

    private fun advance(run: BrowserRun) {
        val next = run.index + 1
        if (next < run.files.size) {
            _run.value = run.copy(index = next, phase = BrowserPhase.PAGE, progress = null, problem = null, reload = run.reload + 1)
            return
        }
        _run.value = run.copy(phase = BrowserPhase.CHECKING, progress = null, problem = null)
        scope?.launch {
            val report = try {
                instances.get(run.instanceId)?.let { instance -> plan?.let { rescan(instance, it, skipped) } }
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
