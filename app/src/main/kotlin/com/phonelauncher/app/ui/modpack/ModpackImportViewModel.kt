package com.phonelauncher.app.ui.modpack

import com.phonelauncher.app.domain.ProgressThrottle
import com.phonelauncher.app.domain.finished
import com.phonelauncher.app.domain.BrowserDownloadController
import com.phonelauncher.app.domain.BrowserFile
import com.phonelauncher.app.domain.BrowserFiles
import com.phonelauncher.app.domain.NewerBuild
import com.phonelauncher.app.domain.OffStep
import com.phonelauncher.app.domain.WontStart
import com.phonelauncher.app.ui.nav.DemoStarter
import java.util.Optional
import java.util.UUID
import kotlin.jvm.optionals.getOrNull
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.SignInNeededException
import androidx.lifecycle.viewModelScope
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.Fix
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.NotEnoughSpaceException
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.InstanceRepository
import kotlinx.coroutines.flow.first
import com.phonelauncher.core.net.isBlockedHost
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.content.modpack.defaultSkip
import com.phonelauncher.content.modpack.removeBrokenByDefault
import com.phonelauncher.core.model.InstallFailure
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.NetworkPolicy
import java.net.URI
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.isControllerMod
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.phonelauncher.app.incoming.ExternalIntentActivity
import com.phonelauncher.app.files.TooLargeException
import kotlinx.coroutines.NonCancellable
import java.io.File
import javax.inject.Inject

sealed interface PackStage {
    data object Pick : PackStage
    data object Copying : PackStage
    /** Downloading a pack from a link; [total] is null when the server doesn't say. */
    data class Downloading(val done: Long, val total: Long?) : PackStage
    data class Checking(val done: Int, val total: Int) : PackStage
    /** Instances were made from this pack's project: the choice between updating one and a new instance comes first. */
    data object Choosing : PackStage
    /** The pack file is being handed to an update of [instanceId]. */
    data class StartingUpdate(val instanceId: String) : PackStage
    data object Review : PackStage
    data class Installing(val progress: InstallProgress?) : PackStage
    /** An update of [instanceId] from this pack started; its Modpack page shows how it goes. */
    data class Updating(val instanceId: String) : PackStage
    /** [unavailableNames] are the first of [unavailableFiles] mods the pack lists that were only on CurseForge. */
    data class Done(
        val instanceId: String?,
        val goneFiles: Int = 0,
        val goneNames: List<String> = emptyList(),
        val unavailableFiles: Int = 0,
        val unavailableNames: List<String> = emptyList(),
        val wontStart: List<WontStart> = emptyList(),
        val newerBuilds: List<NewerBuild> = emptyList(),
        val offSteps: List<OffStep> = emptyList(),
        val offCount: Int = 0,
        /** Pack paths the in-app browser already put into the instance. */
        val browserFetched: Set<String> = emptySet(),
    ) : PackStage
    data class Failed(
        val message: String?,
        val noSpace: Pair<Long, Long>? = null,
        val badLink: LinkProblem? = null,
        val failure: InstallFailure? = null,
        val code: String? = null,
    ) : PackStage
}

/** An installed instance already made from the pack's project, at [version]. */
data class PackMatch(val instanceId: String, val name: String, val version: String?, val minecraftVersion: String, val loader: Loader)

/** Why the choice is showing again after Update was picked. */
sealed interface ChoiceProblem {
    data class Message(val text: String?) : ChoiceProblem
    /** An update of that instance is already waiting or running. */
    data class AlreadyUpdating(val name: String) : ChoiceProblem
    data class NoSpace(val needed: Long, val free: Long) : ChoiceProblem
}

enum class LinkProblem { NOT_A_LINK, NOT_HTTPS, HOST_NOT_ALLOWED, CURSEFORGE, DOWNLOAD_FAILED, TOO_LARGE }

data class ModpackUiState(
    val stage: PackStage = PackStage.Pick,
    val plan: ModpackPlan? = null,
    val skipBroken: Boolean = true,
    val skipped: Set<String> = emptySet(),
    /** Controller mods the user turned back on; every other one installs turned off. */
    val keptControllers: Set<String> = emptySet(),
    val switchMode: Boolean = false,
    /** Graphics modes this phone can't run, so the pack never suggests them. */
    val unusableModes: Set<RendererId> = emptySet(),
    /** No account may download game files, so the pack can't be installed yet. */
    val needsSignIn: Boolean = false,
    val offlineUnlocked: Boolean = false,
    /** Instances made from the same Modrinth project, offered for an update before the review. */
    val matches: List<PackMatch> = emptyList(),
    val choiceProblem: ChoiceProblem? = null,
    /** Set when the pack needs more memory than the phone can give the game. */
    val memory: MemoryShortfall? = null,
) {
    private val listedEntries: List<ModpackEntry> by lazy(LazyThreadSafetyMode.NONE) {
        plan?.entries?.filterNot { it.blocked }.orEmpty()
    }

    val works: Int get() = listedEntries.count { it.verdict.level == Level.WORKS }
    val risky: Int get() = listedEntries.count { it.verdict.level == Level.RISKY }
    val broken: Int get() = listedEntries.count { it.verdict.level == Level.BROKEN && !it.verdict.isControllerMod }
    val controllers: Int get() = listedEntries.count { it.verdict.isControllerMod }
    val unknown: Int get() = listedEntries.count { it.verdict.level == Level.UNKNOWN }

    /** The graphics mode most risky mods ask for, if any. */
    val suggestedMode: RendererId? get() = listedEntries
        .flatMap { e -> e.verdict.fixes.filterIsInstance<Fix.SwitchRenderer>().map { it.to } }
        .filter { it !in unusableModes }
        .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    val skipSet: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        buildSet {
            val listedPaths = listedEntries.mapTo(HashSet()) { it.path }
            skipped.filterTo(this) { it in listedPaths }
            if (skipBroken) listedEntries.filter { it.verdict.level == Level.BROKEN && !it.verdict.isControllerMod }.forEach { add(it.path) }
            listedEntries.filter { it.verdict.isControllerMod && it.path !in keptControllers }.forEach { add(it.path) }
        }
    }

    /** Browser-only files of the pack that the player hasn't skipped and the in-app browser hasn't fetched yet. */
    val browserFiles: List<BrowserFile> get() {
        val done = (stage as? PackStage.Done)?.browserFetched.orEmpty()
        return plan?.let { p -> BrowserFiles.of(p, skipSet).filter { it.path !in done } }.orEmpty()
    }

    val installCount: Int get() = listedEntries.size - skipSet.size

    /** Off and can't be ticked while "remove the ones that won't work" is on; controller mods can always be ticked back on. */
    fun lockedOff(e: ModpackEntry): Boolean = skipBroken && e.verdict.level == Level.BROKEN && !e.verdict.isControllerMod

    fun toggled(path: String): ModpackUiState {
        val controller = listedEntries.any { it.path == path && it.verdict.isControllerMod }
        return when {
            controller -> copy(keptControllers = if (path in keptControllers) keptControllers - path else keptControllers + path)
            else -> copy(skipped = if (path in skipped) skipped - path else skipped + path)
        }
    }
}

@HiltViewModel
class ModpackImportViewModel @Inject constructor(
    private val importer: ModpackImporter,
    private val profiler: DeviceProfiler,
    private val heap: HeapPolicy,
    private val renderers: RendererCatalog,
    private val files: LocalFiles,
    private val paths: LauncherPaths,
    private val work: InstallWork,
    private val gate: DownloadGate,
    private val downloader: Downloader,
    private val instances: InstanceRepository,
    private val managedPacks: ManagedPacks,
    private val settings: SettingsRepository,
    val browser: BrowserDownloadController,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    demo: Optional<DemoStarter>,
    saved: SavedStateHandle,
) : ViewModel() {
    private val _state = MutableStateFlow(ModpackUiState())
    val state: StateFlow<ModpackUiState> = _state.asStateFlow()

    /** Each screen has its own folder, so opening a second pack doesn't delete the one this screen holds. */
    private val importRoot = paths.cacheDir.resolve("import").resolve("modpack")
    private val importDir = importRoot.resolve(UUID.randomUUID().toString())

    /** True once this screen started or picked up a running install; older results are ignored. */
    private var following = false

    init {
        viewModelScope.launch { gate.allowed.collect { ok -> _state.update { it.copy(needsSignIn = !ok) } } }
        viewModelScope.launch { gate.offlineUnlocked.collect { u -> _state.update { it.copy(offlineUnlocked = u) } } }
        demo.getOrNull()?.takeModpack()?.let(::openLocal)
        saved.get<String>(KEY_INCOMING)?.let { path ->
            saved.remove<String>(KEY_INCOMING)
            openIncoming(path)
        }
        viewModelScope.launch {
            work.modpack().collect { status ->
                if (!following && status is InstallStatus.Running) following = true
                if (following) onStatus(status)
            }
        }
    }

    /** Set while Try again waits for the new run to show up, so the failed run it replaces isn't shown again. */
    private var restarting = false

    private fun onStatus(status: InstallStatus?) {
        if (restarting) {
            if (status is InstallStatus.Running) restarting = false else return
        }
        when (status) {
            null -> Unit
            is InstallStatus.Running -> _state.update { it.copy(stage = PackStage.Installing(status.progress)) }
            is InstallStatus.Done -> finish(PackStage.Done(status.instanceId, status.goneFiles, status.goneNames, status.unavailableFiles, status.unavailableNames, status.wontStart, status.newerBuilds, status.offSteps, status.offCount))
            is InstallStatus.Failed -> finish(PackStage.Failed(status.message, failure = status.failure))
            InstallStatus.Cancelled -> finish(PackStage.Pick)
        }
    }

    fun getAllFromBrowser() {
        val s = _state.value
        val done = s.stage as? PackStage.Done ?: return
        val id = done.instanceId ?: return
        val plan = s.plan ?: return
        browser.start(viewModelScope, id, plan, s.skipSet, s.browserFiles) { outcome ->
            _state.update { st ->
                val d = st.stage as? PackStage.Done ?: return@update st
                st.copy(stage = d.copy(
                    browserFetched = d.browserFetched + outcome.fetched,
                    wontStart = outcome.report?.wontStart ?: d.wontStart,
                    newerBuilds = d.newerBuilds + outcome.report?.newerBuilds.orEmpty(),
                ))
            }
        }
    }

    private fun finish(stage: PackStage) {
        following = false
        _state.update { if (stage == PackStage.Pick) ModpackUiState(needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) else it.copy(stage = stage) }
        if ((stage as? PackStage.Failed)?.failure?.resumable != true) viewModelScope.launch { work.cleanUpModpack() }
    }

    /** Try again after a network failure: starts the install again from the pack and files the failed run kept. */
    fun retryInstall() {
        if ((_state.value.stage as? PackStage.Failed)?.failure?.resumable != true) return
        restarting = true
        following = true
        _state.update { it.copy(stage = PackStage.Installing(null)) }
        viewModelScope.launch {
            try {
                if (!work.retryModpack()) {
                    restarting = false
                    following = false
                    _state.update { it.copy(stage = PackStage.Pick) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInNeededException) {
                restarting = false
                following = false
                _state.update { it.copy(stage = PackStage.Pick, needsSignIn = true) }
            } catch (e: Exception) {
                restarting = false
                following = false
                _state.update { it.copy(stage = PackStage.Failed(e.message)) }
            }
        }
    }
    private var job: Job? = null
    private var pack: File? = null

    init {
        // Folders of screens the app was killed under; a day keeps any screen still open safe.
        viewModelScope.launch(io) {
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            importRoot.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        }
    }

    override fun onCleared() {
        browser.stop()
        val dir = importDir
        CoroutineScope(io).launch { dir.deleteRecursively() }
    }

    fun picked(uri: String?) {
        uri ?: return
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { ModpackUiState(stage = PackStage.Copying, needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) }
            try {
                withContext(io) { importDir.deleteRecursively() }
                val file = files.copyInto(uri, importDir)
                pack = file
                inspect(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(stage = PackStage.Failed(e.message)) }
            }
        }
    }

    /**
     * Downloads a pack from an https link. The network guard only lets the launcher's own hosts through
     * (Modrinth, GitHub), so other links are refused here with a clear reason; a CurseForge link gets its own message.
     */
    fun fromUrl(text: String, maxBytes: Long = ExternalIntentActivity.MODPACK_LIMIT) {
        val url = runCatching { URI(text.trim()) }.getOrNull()?.takeIf { it.isAbsolute && !it.host.isNullOrBlank() }
        val problem = when {
            url == null -> LinkProblem.NOT_A_LINK
            !url.scheme.equals("https", ignoreCase = true) -> LinkProblem.NOT_HTTPS
            url.host.lowercase().let { it == "curseforge.com" || it.endsWith(".curseforge.com") } -> LinkProblem.CURSEFORGE
            url.host.lowercase() !in NetworkPolicy.ALLOWED -> LinkProblem.HOST_NOT_ALLOWED
            else -> null
        }
        if (problem != null || url == null) {
            _state.update { it.copy(stage = PackStage.Failed(null, badLink = problem)) }
            return
        }
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { ModpackUiState(stage = PackStage.Downloading(0, null), needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) }
            val name = url.path.orEmpty().substringAfterLast('/').ifBlank { null }?.replace(Regex("[^A-Za-z0-9._+-]"), "_")
                ?.takeIf { it.endsWith(".zip") || it.endsWith(".mrpack") } ?: "pack.zip"
            val file = File(importDir, name)
            try {
                withContext(io) { importDir.deleteRecursively() }
                val throttle = ProgressThrottle()
                downloader.downloadAll(listOf(DownloadRequest(url.toString(), file.path)), parallelism = 1).collect { p ->
                    if (p.doneBytes > maxBytes || (p.totalBytes ?: 0L) > maxBytes) throw TooLargeException(maxBytes)
                    if (throttle.pass(p.doneFiles == p.totalFiles)) _state.update { it.copy(stage = PackStage.Downloading(p.doneBytes, p.totalBytes)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TooLargeException) {
                withContext(NonCancellable + io) { importDir.deleteRecursively() }
                _state.update { it.copy(stage = PackStage.Failed(null, badLink = LinkProblem.TOO_LARGE)) }
                return@launch
            } catch (e: Exception) {
                val blocked = e.isBlockedHost()
                _state.update { it.copy(stage = PackStage.Failed(null, badLink = if (blocked) LinkProblem.HOST_NOT_ALLOWED else LinkProblem.DOWNLOAD_FAILED)) }
                return@launch
            }
            pack = file
            inspect(file)
        }
    }

    /** Takes a pack another app opened; only files in the incoming folder are accepted. */
    private fun openIncoming(path: String) {
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { ModpackUiState(stage = PackStage.Copying, needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) }
            val file = try {
                withContext(io) { moveIncoming(File(path)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (file == null) {
                _state.update { it.copy(stage = PackStage.Failed(null)) }
                return@launch
            }
            pack = file
            inspect(file)
        }
    }

    private fun moveIncoming(source: File): File? {
        val root = paths.cacheDir.resolve("incoming").canonicalFile
        val file = source.canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.isFile) return null
        importDir.deleteRecursively()
        importDir.mkdirs()
        val target = File(importDir, file.name)
        if (!file.renameTo(target)) {
            file.copyTo(target, overwrite = true)
            file.delete()
        }
        file.parentFile?.takeIf { it != root }?.delete()
        return target
    }

    /** Inspects a file already on disk (demo starts). */
    fun openLocal(file: File) {
        pack = file
        job?.cancel()
        job = viewModelScope.launch { inspect(file) }
    }

    private suspend fun inspect(file: File) {
        val device = profiler.profile()
        if (device.vulkan?.isCpu != false) {
            val unusable = withContext(io) { renderers.renderers() }.filter { it.needsVulkan }.map { it.id }.toSet()
            _state.update { it.copy(unusableModes = unusable) }
        }
        importer.inspect(file, device).collect { i ->
            when (i) {
                is ModpackInspection.Checking -> _state.update { it.copy(stage = PackStage.Checking(i.done, i.total)) }
                is ModpackInspection.Ready -> {
                    val matches = if (settings.settings.first().suggestPackUpdate) matches(i.plan) else emptyList()
                    _state.update {
                        val plan = i.plan.copy(settings = fitToPhone(i.plan.settings, heap, device))
                        val skip = plan.defaultSkip()
                        it.copy(
                            stage = if (matches.isEmpty()) PackStage.Review else PackStage.Choosing,
                            plan = plan, skipBroken = plan.removeBrokenByDefault(), skipped = skip, matches = matches,
                            memory = heap.memoryShortfall(device, plan.minecraftVersion, plan.loader, plan.entries.count { e -> e.path !in skip }),
                        )
                    }
                }
                is ModpackInspection.Failed -> _state.update { it.copy(stage = PackStage.Failed(i.message, code = i.code)) }
            }
        }
    }

    fun setSkipBroken(skip: Boolean) = _state.update { it.copy(skipBroken = skip) }

    fun toggleEntry(path: String) = _state.update { s -> s.toggled(path) }

    fun setSwitchMode(on: Boolean) = _state.update { it.copy(switchMode = on) }

    /** Like Prism's "Suggest to update an existing instance": a pack whose project is already installed asks first. */
    private suspend fun matches(plan: ModpackPlan): List<PackMatch> {
        val project = plan.project ?: return emptyList()
        return try {
            instances.instances().first().filter { it.installed }.mapNotNull { instance ->
                managedPacks.load(instance.id)
                    ?.takeIf { it.source == project.source && it.projectId == project.id }
                    ?.let { PackMatch(instance.id, instance.name, it.version, instance.minecraftVersion, instance.loader) }
            }.sortedBy { it.name.lowercase() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Install as new instance: on to the review, whose choices only ever apply to a new install. */
    fun reviewNew() = _state.update { s -> if (s.stage == PackStage.Choosing) s.copy(stage = PackStage.Review, choiceProblem = null) else s }

    /**
     * Updates [instanceId] from this pack through the Modpack page's update, which keeps saves, options.txt and added mods.
     * When it can't start, the choice shows again with the reason and the pack is kept for another try or a new instance.
     */
    fun updateExisting(instanceId: String) {
        val s = _state.value
        val file = pack ?: return
        val match = s.matches.firstOrNull { it.instanceId == instanceId } ?: return
        if (s.stage != PackStage.Choosing) return
        _state.update { it.copy(stage = PackStage.StartingUpdate(instanceId), choiceProblem = null) }
        job = viewModelScope.launch {
            val problem: ChoiceProblem? = try {
                if (work.updateModpack(instanceId, null, file)) {
                    pack = null
                    cleanUp()
                    null
                } else {
                    ChoiceProblem.AlreadyUpdating(match.name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInNeededException) {
                _state.update { it.copy(stage = PackStage.Choosing, needsSignIn = true) }
                return@launch
            } catch (e: NotEnoughSpaceException) {
                ChoiceProblem.NoSpace(e.neededBytes, e.freeBytes)
            } catch (e: Exception) {
                ChoiceProblem.Message(e.message)
            }
            _state.update { it.copy(stage = if (problem == null) PackStage.Updating(instanceId) else PackStage.Choosing, choiceProblem = problem) }
        }
    }

    fun install() {
        val s = _state.value
        if (s.stage != PackStage.Review) return
        val plan = s.plan ?: return
        val file = pack ?: return
        val config = plan.settings.copy(rendererOverride = if (s.switchMode) s.suggestedMode else null)
        job?.cancel()
        job = viewModelScope.launch {
            if (!gate.check()) {
                _state.update { it.copy(needsSignIn = true) }
                return@launch
            }
            _state.update { it.copy(stage = PackStage.Installing(null)) }
            try {
                work.installModpack(plan, file, s.skipSet, config)
                pack = null
                following = true
                cleanUp()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInNeededException) {
                _state.update { it.copy(stage = PackStage.Review, needsSignIn = true) }
            } catch (e: Exception) {
                val space = (e as? NotEnoughSpaceException)?.let { it.neededBytes to it.freeBytes }
                _state.update { it.copy(stage = PackStage.Failed(e.message, space)) }
            }
        }
    }

    /** Cancels the check, or the install; the importer removes a half-made instance itself. */
    fun cancel() {
        if (_state.value.stage is PackStage.StartingUpdate) return
        job?.cancel()
        if (_state.value.stage is PackStage.Installing) {
            work.cancelModpack()
            return
        }
        pack = null
        _state.update { ModpackUiState(needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) }
        viewModelScope.launch { cleanUp() }
    }

    fun reset() {
        job?.cancel()
        pack = null
        _state.update { ModpackUiState(needsSignIn = it.needsSignIn, offlineUnlocked = it.offlineUnlocked) }
        viewModelScope.launch { cleanUp() }
    }

    private suspend fun cleanUp() = withContext(io) { importDir.deleteRecursively() }

    private companion object {
        const val KEY_INCOMING = "incomingFile"
    }
}

/** The memory a pack asks for, kept only when this phone can give it; an instance made on a computer often asks for more. */
internal fun fitToPhone(settings: InstanceSettings, heap: HeapPolicy, device: DeviceProfile): InstanceSettings {
    val range = heap.minHeapMb()..heap.maxHeapMb(device)
    return settings.copy(
        heapMbOverride = settings.heapMbOverride?.takeIf { it in range },
        minHeapMbOverride = settings.minHeapMbOverride?.takeIf { it in range },
    )
}
