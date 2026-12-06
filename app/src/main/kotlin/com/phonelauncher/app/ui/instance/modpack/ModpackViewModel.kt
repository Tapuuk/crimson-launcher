package com.phonelauncher.app.ui.instance.modpack

import com.phonelauncher.app.domain.ProgressThrottle
import com.phonelauncher.app.domain.finished
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.app.work.GameRunningException
import com.phonelauncher.app.work.ModpackBusyException
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.modpack.PackVersion
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.app.files.TooLargeException
import com.phonelauncher.app.incoming.ExternalIntentActivity
import java.net.URI
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ModpackPageState(
    val loading: Boolean = true,
    val instance: Instance? = null,
    val pack: ManagedPack? = null,
    /** Versions that keep the instance's Minecraft version and loader, newest first. */
    val versions: List<PackVersion> = emptyList(),
    /** Versions for another Minecraft version or loader, shown apart with what they change. */
    val otherVersions: List<PackVersion> = emptyList(),
    /** Nothing newer than the installed version keeps the instance's Minecraft version and loader. */
    val upToDate: Boolean = false,
    val versionsFailed: Boolean = false,
    val updating: InstallProgress? = null,
    /** The update runs as background work, which keeps going after the page is left. */
    val updatingInBackground: Boolean = false,
    /** The version whose changelog shows; Update installs it. Starts on the newest for this Minecraft version and loader. */
    val picked: PackVersion? = null,
    /** What Update will install, waiting for the user to confirm: a version, or a picked file. */
    val confirm: UpdateTarget? = null,
    val result: UpdateResult? = null,
    val resultId: Long = 0L,
    val needsSignIn: Boolean = false,
    /** A pasted link is being looked up. */
    val checkingLink: Boolean = false,
    /** Why the pasted link can't update this pack. */
    val linkProblem: PackLinkProblem? = null,
) {
    val busy: Boolean get() = updating != null
    val canUpdate: Boolean get() = picked != null && picked.id != pack?.versionId
}

sealed interface UpdateTarget {
    data class Version(val version: PackVersion) : UpdateTarget
    data class File(val uri: String, val name: String) : UpdateTarget
    /** A pack file from a pasted link, fetched when the update starts. */
    data class Download(val url: String, val fileName: String, val name: String) : UpdateTarget
}

sealed interface UpdateResult {
    data class Done(
        val version: String,
        val turnedOff: List<String> = emptyList(),
        val deleted: List<String> = emptyList(),
    ) : UpdateResult
    /** Left-out files come back with the next update; this pack's current version can't be fetched again. */
    data object BackNextUpdate : UpdateResult
    data class Failed(val message: String) : UpdateResult
    data class DownloadFailed(val tooLarge: Boolean) : UpdateResult
}

@HiltViewModel(assistedFactory = ModpackViewModel.Factory::class)
class ModpackViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val packs: ManagedPacks,
    private val work: InstallWork,
    private val files: LocalFiles,
    private val paths: LauncherPaths,
    private val downloader: Downloader,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ModpackViewModel
    }

    private val _state = MutableStateFlow(ModpackPageState())
    val state: StateFlow<ModpackPageState> = _state.asStateFlow()
    private var job: Job? = null
    private var linkJob: Job? = null

    /** True once this page started or saw a running update; an older run's result isn't shown again. */
    private var following = false

    init {
        load()
        viewModelScope.launch {
            work.modpackUpdate(instanceId).collect { status ->
                if (status is InstallStatus.Running) following = true
                if (!following) return@collect
                when (status) {
                    is InstallStatus.Running -> _state.update {
                        it.copy(updating = status.progress ?: InstallProgress("MODPACK_DOWNLOAD", "", 0, null, 0, null), updatingInBackground = true)
                    }
                    is InstallStatus.Done -> finish(UpdateResult.Done(packs.load(instanceId)?.version.orEmpty(), status.turnedOff, status.deleted))
                    is InstallStatus.Failed -> finish(UpdateResult.Failed(status.message.orEmpty()))
                    InstallStatus.Cancelled -> finish(null)
                    null -> Unit
                }
            }
        }
    }

    private fun finish(result: UpdateResult?) {
        following = false
        _state.update {
            it.copy(
                updating = null,
                updatingInBackground = false,
                result = result,
                resultId = if (result != null) it.resultId + 1 else it.resultId,
                picked = if (result is UpdateResult.Done) null else it.picked,
            )
        }
        if (result is UpdateResult.Done) load()
    }

    fun load() {
        viewModelScope.launch {
            val instance = instances.get(instanceId)
            val pack = packs.load(instanceId) ?: instance?.modpackSource?.let(::fromSource)
            _state.update { s ->
                val known = s.versions + s.otherVersions
                val choice = choosePackVersion(instance, pack?.versionId, known).takeIf { known.isNotEmpty() }
                s.copy(
                    loading = false, instance = instance, pack = pack, versionsFailed = false,
                    upToDate = choice?.upToDate ?: s.upToDate,
                    picked = s.picked ?: choice?.preselect,
                )
            }
            if (pack?.projectId == null || pack.source != ModSource.MODRINTH) return@launch
            val versions = try {
                packs.versions(pack)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(versionsFailed = true) }
                return@launch
            }
            val choice = choosePackVersion(instance, pack.versionId, versions)
            _state.update { s ->
                s.copy(
                    versions = choice.same,
                    otherVersions = choice.other,
                    upToDate = choice.upToDate,
                    picked = s.picked?.let { p -> versions.firstOrNull { it.id == p.id } } ?: choice.preselect,
                )
            }
        }
    }

    fun pick(version: PackVersion) = _state.update { it.copy(picked = version) }

    fun askUpdate() = _state.update { s -> s.copy(confirm = s.picked?.takeIf { s.canUpdate }?.let(UpdateTarget::Version)) }

    fun askFile(uri: String?) {
        uri ?: return
        _state.update { it.copy(confirm = UpdateTarget.File(uri, files.displayName(uri))) }
    }

    fun dismissConfirm() = _state.update { it.copy(confirm = null) }

    /**
     * Update from a pasted link: a version of this pack on Modrinth, which asks to confirm like a picked
     * version, or a pack file on the launcher's hosts, which goes the way of Update from file.
     */
    fun fromLink(text: String) {
        val pack = _state.value.pack ?: return
        if (linkJob?.isActive == true || job?.isActive == true) return
        linkJob = viewModelScope.launch {
            _state.update { it.copy(checkingLink = true, linkProblem = null) }
            val target = try {
                resolve(PackLink.parse(text), pack)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkRefused) {
                _state.update { it.copy(checkingLink = false, linkProblem = e.problem) }
                return@launch
            } catch (e: Exception) {
                _state.update { it.copy(checkingLink = false, linkProblem = PackLinkProblem.LOOKUP_FAILED) }
                return@launch
            }
            _state.update { s ->
                s.copy(checkingLink = false, confirm = target, picked = (target as? UpdateTarget.Version)?.version ?: s.picked)
            }
        }
    }

    fun dismissLinkProblem() = _state.update { it.copy(linkProblem = null) }

    private class LinkRefused(val problem: PackLinkProblem) : Exception()

    private suspend fun resolve(link: PackLink, pack: ManagedPack): UpdateTarget = when (link) {
        is PackLink.Bad -> throw LinkRefused(link.problem)
        PackLink.ModrinthProject -> throw LinkRefused(PackLinkProblem.NO_VERSION)
        is PackLink.ModrinthVersion -> {
            if (pack.source != ModSource.MODRINTH || pack.projectId == null) throw LinkRefused(PackLinkProblem.OTHER_PACK)
            val listed = _state.value.let { it.versions + it.otherVersions }.ifEmpty { packs.versions(pack) }
            val version = listed.firstOrNull { it.id == link.version } ?: listed.firstOrNull { it.versionNumber == link.version }
            UpdateTarget.Version(version ?: throw LinkRefused(PackLinkProblem.OTHER_PACK))
        }
        PackLink.CurseForge -> throw LinkRefused(PackLinkProblem.CURSEFORGE)
        is PackLink.File -> {
            val host = URI(link.url).host.orEmpty().lowercase()
            if (host !in NetworkPolicy.ALLOWED) throw LinkRefused(PackLinkProblem.HOST_NOT_ALLOWED)
            UpdateTarget.Download(link.url, link.name, link.name)
        }
    }

    fun dismissResult() = _state.update { it.copy(result = null) }

    fun clearSignInNeeded() = _state.update { if (it.needsSignIn) it.copy(needsSignIn = false) else it }

    fun update() {
        val target = _state.value.confirm ?: return
        start {
            when (target) {
                is UpdateTarget.Version -> work.updateModpack(instanceId, target.version.id, null)
                is UpdateTarget.File -> work.updateModpack(instanceId, null, files.copyInto(target.uri, it))
                is UpdateTarget.Download -> work.updateModpack(instanceId, null, download(target, it))
            }
            true
        }
    }

    /** Forgets the files left out at install or by earlier updates, then installs the current version again to bring them in. */
    fun bringBackLeftOut() {
        val pack = _state.value.pack ?: return
        start {
            packs.bringBackLeftOut(instanceId)
            val again = pack.versionId?.takeIf { pack.source == ModSource.MODRINTH && pack.projectId != null }
            load()
            if (again != null) work.updateModpack(instanceId, again, null) else _state.update { it.copy(result = UpdateResult.BackNextUpdate, resultId = it.resultId + 1) }
            again != null
        }
    }

    private suspend fun download(target: UpdateTarget.Download, dir: File): File {
        val file = File(dir, target.fileName)
        val limit = ExternalIntentActivity.MODPACK_LIMIT
        try {
            val throttle = ProgressThrottle()
            downloader.downloadAll(listOf(DownloadRequest(target.url, file.path)), parallelism = 1).collect { p ->
                if (p.doneBytes > limit || (p.totalBytes ?: 0L) > limit) throw TooLargeException(limit)
                if (throttle.pass(p.doneFiles == p.totalFiles)) _state.update { it.copy(updating = InstallProgress("MODPACK_DOWNLOAD", "", p.doneBytes, p.totalBytes, 0, null)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TooLargeException) {
            throw DownloadProblem(tooLarge = true)
        } catch (e: Exception) {
            throw DownloadProblem(tooLarge = false)
        }
        return file
    }

    private class DownloadProblem(val tooLarge: Boolean) : Exception()

    /** Runs [block], which returns whether it queued an update for this page to follow. */
    private fun start(block: suspend (dir: File) -> Boolean) {
        if (job?.isActive == true) {
            _state.update { it.copy(confirm = null) }
            return
        }
        _state.update { it.copy(confirm = null, result = null) }
        job = viewModelScope.launch {
            val dir = File(paths.cacheDir, "modpack-update-file")
            try {
                withContext(io) { dir.deleteRecursively() }
                if (block(dir)) following = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInNeededException) {
                _state.update { it.copy(needsSignIn = true) }
            } catch (e: GameRunningException) {
                _state.update { it.copy(result = UpdateResult.Failed(e.message.orEmpty()), resultId = it.resultId + 1) }
            } catch (e: ModpackBusyException) {
                _state.update { it.copy(result = UpdateResult.Failed(e.message.orEmpty()), resultId = it.resultId + 1) }
            } catch (e: DownloadProblem) {
                _state.update { it.copy(result = UpdateResult.DownloadFailed(e.tooLarge), resultId = it.resultId + 1) }
            } catch (e: Exception) {
                _state.update { it.copy(result = UpdateResult.Failed(""), resultId = it.resultId + 1) }
            } finally {
                withContext(NonCancellable + io) { dir.deleteRecursively() }
                if (!following) _state.update { it.copy(updating = null, updatingInBackground = false) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        if (_state.value.updating != null) work.cancelModpackUpdate(instanceId)
    }

    /** Instances installed before modpack.json existed only have `source:name@version`. */
    private fun fromSource(source: String): ManagedPack? {
        val kind = when (source.substringBefore(':')) {
            "modrinth" -> ModSource.MODRINTH
            else -> return null
        }
        val rest = source.substringAfter(':')
        return ManagedPack(kind, rest.substringBefore('@'), rest.substringAfter('@', "").ifBlank { null })
    }
}

/** Instances made from a Modrinth pack get a Modpack page; Prism imports and plain instances don't. */
fun Instance.hasModpackPage(): Boolean = modpackSource?.substringBefore(':') == "modrinth"
