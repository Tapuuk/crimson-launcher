package com.phonelauncher.app.ui.mod

import com.phonelauncher.app.domain.dependenciesFirst
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.app.ui.instance.packs.ResourcePacks
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.launch.EditKind
import com.phonelauncher.content.worlds.WorldInUseException
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.ModVerdicts
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.domain.toMetadata
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.isControllerMod
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.phonelauncher.content.mods.ModUpdateResult
import com.phonelauncher.content.mods.ModUpdates
import java.io.File

private data class RequiredChanges(
    val failed: MutableList<String> = mutableListOf(),
    val added: MutableMap<String, String> = mutableMapOf(),
    val turnedOn: MutableMap<String, String> = mutableMapOf(),
)

enum class InstallStep { DOWNLOADING, CHECKING, INSTALLING }

data class ModDetailUiState(
    val loading: Boolean = true,
    val error: Boolean = false,
    val instance: Instance? = null,
    val project: ModProject? = null,
    val verdict: CompatVerdict = CompatVerdict.UNKNOWN,
    val deepScanned: Boolean = false,
    val history: List<ModOutcome> = emptyList(),
    val versions: List<ModMetadata> = emptyList(),
    val selectedVersionId: String? = null,
    val installedFile: String? = null,
    /** Which of [versions] [installedFile] is, when known. */
    val installedVersionId: String? = null,
    /** Whether the installed file can be swapped for the selected version in place. */
    val canSwitch: Boolean = false,
    val step: InstallStep? = null,
    /** Set when the deep scan says it won't work; the user can still install. */
    val blocked: Boolean = false,
    val installFailed: Boolean = false,
    /** Required mods the selected version brings along that the game doesn't have yet. */
    val alsoInstalls: List<RequiredMod> = emptyList(),
    /** Project titles of the selected version's dependencies, by project id. */
    val dependencyTitles: Map<String, String> = emptyMap(),
    /** The mod being fetched or installed right now, when it isn't this page's own. */
    val stepTitle: String? = null,
    /** Set when the required mods couldn't be looked up; installing tries again first. */
    val requiredCheckFailed: Boolean = false,
    /** The installed file has no saved verdict, so nothing was checked for it. */
    val installedUnchecked: Boolean = false,
    /** Where a data pack can go; null for other types. */
    val dataPackTargets: List<DataPackTarget>? = null,
    val dataPackTarget: DataPackTarget? = null,
) {
    val selected: ModMetadata? get() = versions.firstOrNull { it.versionId == selectedVersionId } ?: versions.firstOrNull()

    /** A version other than the installed one is selected, so Install swaps the file instead of adding one. */
    val switching: Boolean
        get() = canSwitch && installedFile != null && installedVersionId != null && selected?.versionId != installedVersionId
}

@HiltViewModel(assistedFactory = ModDetailViewModel.Factory::class)
class ModDetailViewModel @AssistedInject constructor(
    @Assisted("instanceId") val instanceId: String,
    @Assisted("projectId") val projectId: String,
    @Assisted source: ModSource,
    @Assisted val type: ProjectType?,
    private val instances: InstanceRepository,
    sources: ModSources,
    private val compat: CompatChecker,
    private val history: CompatHistory,
    private val contexts: CompatContexts,
    private val installer: ModInstaller,
    modIndex: ModIndex,
    private val edits: ContentEdits,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val dataPackTargets: DataPackTargets? = null,
    private val paths: LauncherPaths? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(@Assisted("instanceId") instanceId: String, @Assisted("projectId") projectId: String, source: ModSource, type: ProjectType?): ModDetailViewModel
    }

    private val repo = sources.of(source)
    private val verdicts = ModVerdicts(compat)
    private val required = RequiredMods(repo, modIndex)
    private val titles = mutableMapOf<String, String>()
    private var depsJob: Job? = null
    private var loadJob: Job? = null
    private val _requiredFailed = Channel<List<String>>(Channel.BUFFERED)
    /** Titles of required mods that could not be installed alongside this one. */
    val requiredFailed: Flow<List<String>> = _requiredFailed.receiveAsFlow()

    private val _notUndone = Channel<List<String>>(Channel.BUFFERED)
    /** Titles of required mods put in for a mod that wasn't installed and that couldn't be taken out again. */
    val notUndone: Flow<List<String>> = _notUndone.receiveAsFlow()

    private val _busy = Channel<Boolean>(Channel.BUFFERED)

    /** A change refused by [ContentEdits]; true when the game is running. */
    val busy: Flow<Boolean> = _busy.receiveAsFlow()
    private val _requiredCheckFailed = Channel<Unit>(Channel.BUFFERED)
    /** The required mods couldn't be looked up, so nothing was installed. */
    val requiredCheckFailed: Flow<Unit> = _requiredCheckFailed.receiveAsFlow()
    private val _state = MutableStateFlow(ModDetailUiState())
    val state: StateFlow<ModDetailUiState> = _state.asStateFlow()
    private val _installed = Channel<Installed>(Channel.BUFFERED)
    /** Emits once per successful install. */
    val installed: Flow<Installed> = _installed.receiveAsFlow()

    private val _installFailed = Channel<Unit>(Channel.BUFFERED)
    /** Emits when an install fails. */
    val installFailed: Flow<Unit> = _installFailed.receiveAsFlow()

    private val _removeFailed = Channel<Unit>(Channel.BUFFERED)
    /** Emits when removing an installed file fails. */
    val removeFailed: Flow<Unit> = _removeFailed.receiveAsFlow()

    data class Installed(val fileName: String)
    private var job: Job? = null
    private var cached: File? = null

    init {
        load()
    }

    /** The three lookups are independent, so they run together; a newer call cancels the one before. */
    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = false) }
            try {
                val instance = instances.get(instanceId) ?: error("missing instance")
                val (project, ctx, versions) = coroutineScope {
                    val p = async { repo.project(projectId) }
                    val c = async { contexts.forInstance(instance) }
                    val v = async { if (type != null) repo.versions(projectId, instance, type) else repo.versions(projectId, instance) }
                    Triple(p.await(), c.await(), v.await())
                }
                val meta = versions.firstOrNull() ?: project.toMetadata()
                val installedMod = ctx.installedMods.firstOrNull { it.metadata?.projectId == projectId }
                // The mods list shows the installed file's own verdict, so this page shows the same one.
                val verdict = if (installedMod != null) {
                    installedMod.verdict ?: CompatVerdict.UNKNOWN
                } else {
                    verdicts.of(repo, listOf(project.title to meta), ctx).single()
                }
                val modKey = meta.modId ?: projectId
                val targets = if (type == ProjectType.DATAPACK) dataPackTargets?.of(instance).orEmpty() else null
                val target = targets?.let { t -> _state.value.dataPackTarget?.takeIf { it in t } ?: dataPackTargets?.preferred(instanceId, t) }
                val packType = (type ?: meta.projectType)?.takeIf { it == ProjectType.RESOURCEPACK || it == ProjectType.SHADER }
                val installedPack = packType?.let { installer.packs(instance, it).firstOrNull { p -> p.projectId == projectId } }
                val installedFile = when {
                    targets != null -> installedDataPack(target, versions)
                    packType != null -> installedPack?.fileName
                    else -> installedMod?.fileName
                }
                val installedVersion = when {
                    targets != null -> versionOf(installedFile, versions)
                    packType != null -> installedPack?.let { p -> versions.firstOrNull { it.versionId != null && it.versionId == p.versionId } }
                        ?: versionOf(installedFile, versions)
                    else -> installedMod?.let { installedVersion(it, versions) }
                }
                val selectedVersion = installedVersion ?: versions.firstOrNull()
                _state.update {
                    it.copy(
                        loading = false,
                        instance = instance,
                        project = project,
                        verdict = verdict,
                        deepScanned = verdict.scanned,
                        history = history.outcomes(ctx.device.deviceKey, modKey).sortedByDescending { o -> o.atEpochMs },
                        versions = versions,
                        selectedVersionId = selectedVersion?.versionId,
                        installedFile = installedFile,
                        installedVersionId = installedVersion?.versionId,
                        canSwitch = targets == null && packType == null && paths != null,
                        installedUnchecked = installedMod != null && installedMod.verdict == null,
                        dataPackTargets = targets,
                        dataPackTarget = target,
                    )
                }
                selectedVersion?.let(::loadDependencies)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = true) }
            }
        }
    }

    /** The store version an installed mod came from: by saved version id, then file hash, then file name. */
    private fun installedVersion(mod: InstalledMod, versions: List<ModMetadata>): ModMetadata? =
        versions.firstOrNull { it.versionId != null && it.versionId == mod.metadata?.versionId }
            ?: versions.firstOrNull { it.sha1 != null && it.sha1.equals(mod.sha1, ignoreCase = true) }
            ?: versionOf(mod.fileName, versions)

    private fun versionOf(fileName: String?, versions: List<ModMetadata>): ModMetadata? {
        val name = fileName?.removeSuffix(PackFiles.DISABLED) ?: return null
        return versions.firstOrNull { it.fileName != null && it.fileName == name }
    }

    private val CompatVerdict.scanned: Boolean get() = reasons.any { it.source == ReasonSource.DEEP_SCAN }

    fun selectVersion(versionId: String) {
        if (_state.value.step != null) return
        cached?.delete()
        cached = null
        _state.update {
            it.copy(
                selectedVersionId = versionId,
                blocked = false,
                deepScanned = false,
                verdict = CompatVerdict.UNKNOWN,
            )
        }
        val selected = _state.value.selected ?: return
        loadDependencies(selected)
        val instance = _state.value.instance ?: return
        val title = _state.value.project?.title ?: selected.name
        viewModelScope.launch {
            val v = runCatching { verdicts.of(repo, listOf(title to selected), contexts.forInstance(instance)).single() }.getOrNull() ?: return@launch
            _state.update { if (it.selectedVersionId == versionId && !it.deepScanned) it.copy(verdict = v) else it }
        }
    }

    private fun loadDependencies(meta: ModMetadata) {
        val instance = _state.value.instance ?: return
        depsJob?.cancel()
        _state.update { it.copy(alsoInstalls = emptyList(), requiredCheckFailed = false) }
        depsJob = viewModelScope.launch {
            val ids = meta.dependencies.filter { it.kind != DependencyKind.EMBEDDED }.mapNotNull { it.projectId }.filter { it !in titles }
            coroutineScope {
                ids.distinct().map { id -> async { id to titleOf(id) } }.awaitAll()
            }.forEach { (id, title) -> if (title != null) titles[id] = title }
            _state.update { it.copy(dependencyTitles = titles.toMap()) }
            if (_state.value.installedFile == null) resolveRequired(meta, instance)
        }
    }

    private suspend fun resolveRequired(meta: ModMetadata, instance: Instance): Boolean = try {
        val extras = required.resolve(meta, contexts.forInstance(instance))
        _state.update { it.copy(alsoInstalls = extras, requiredCheckFailed = false) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        _state.update { it.copy(alsoInstalls = emptyList(), requiredCheckFailed = true) }
        false
    }

    /** Catches worlds made or deleted since the page opened. */
    fun refreshDataPackTargets() {
        val instance = _state.value.instance ?: return
        val targets = dataPackTargets ?: return
        viewModelScope.launch {
            val found = targets.of(instance)
            val target = _state.value.dataPackTarget?.takeIf { it in found } ?: targets.preferred(instanceId, found)
            val file = installedDataPack(target, _state.value.versions)
            val version = versionOf(file, _state.value.versions)?.versionId
            _state.update { it.copy(dataPackTargets = found, dataPackTarget = target, installedFile = file, installedVersionId = version) }
        }
    }

    /** Picks where the data pack goes; the page then shows whether that world already has it. */
    fun chooseDataPackTarget(target: DataPackTarget) {
        dataPackTargets?.pick(instanceId, target)
        _state.update { it.copy(dataPackTarget = target) }
        viewModelScope.launch {
            val file = installedDataPack(target, _state.value.versions)
            val version = versionOf(file, _state.value.versions)?.versionId
            _state.update { if (it.dataPackTarget == target) it.copy(installedFile = file, installedVersionId = version, installedUnchecked = false) else it }
        }
    }

    /** The file of one of [versions] that [target]'s folder holds, turned on or off. */
    private suspend fun installedDataPack(target: DataPackTarget?, versions: List<ModMetadata>): String? {
        val targets = dataPackTargets ?: return null
        target ?: return null
        return withContext(io) {
            val dir = targets.dir(instanceId, target)
            versions.mapNotNull { it.fileName }.distinct().firstOrNull { PackFiles.fileOf(dir, it) != null }
        }
    }

    /** Downloads into the scan cache, scans, and installs unless the scan says it won't work. */
    fun install(force: Boolean = false) {
        if (job?.isActive == true) return
        val s = _state.value
        val instance = s.instance ?: return
        if (s.dataPackTargets != null && s.dataPackTarget == null) return
        val into = s.dataPackTarget?.let(DataPackTargets::folder)
        val meta = (s.selected ?: return).let {
            it.copy(projectTitle = s.project?.title, iconUrl = it.iconUrl ?: s.project?.iconUrl, projectType = it.projectType ?: type)
        }
        if (s.switching) {
            switchVersion(instance, s.installedFile ?: return, meta, force)
            return
        }
        job = viewModelScope.launch {
            try {
                _state.update { it.copy(step = InstallStep.DOWNLOADING, blocked = false, installFailed = false) }
                depsJob?.join()
                if (_state.value.requiredCheckFailed && !resolveRequired(meta, instance)) {
                    _state.update { it.copy(step = null) }
                    _requiredCheckFailed.send(Unit)
                    return@launch
                }
                val reused = cached?.takeIf { it.exists() && force }
                val file = reused ?: installer.fetch(meta)
                cached = file
                val extras = notCarriedBy(file, dependenciesFirst(_state.value.alsoInstalls))
                _state.update { it.copy(alsoInstalls = extras) }
                val fetched = fetchRequired(extras)
                _state.update { it.copy(step = InstallStep.INSTALLING, stepTitle = null) }
                // One mark for the lot: the required mods go in first, so the page's own mod is scanned with them in place.
                val outcome = try {
                    edits.edit(instance.id) {
                        val changes = RequiredChanges()
                        var mod: InstalledMod? = null
                        var placed = false
                        try {
                            installRequired(extras, fetched, instance, changes)
                            val scan = if (reused != null) {
                                s.verdict.takeIf { s.deepScanned }
                            } else {
                                _state.update { it.copy(step = InstallStep.CHECKING, stepTitle = null) }
                                compat.deep(file, contexts.forInstance(instance), meta).also { verdict ->
                                    _state.update { it.copy(verdict = verdict, deepScanned = true) }
                                }
                            }
                            if (force || scan == null || scan.level != Level.BROKEN) {
                                _state.update { it.copy(step = InstallStep.INSTALLING) }
                                // A cancel arriving as the install returns must not make a mod that is in place look missing.
                                if (into != null) {
                                    withContext(NonCancellable) { installer.installDataPack(file, meta, instance, into) }
                                    placed = true
                                    cached = null
                                    _state.update { it.copy(installedFile = meta.fileName ?: file.name, installedVersionId = meta.versionId, installedUnchecked = false, alsoInstalls = emptyList()) }
                                } else {
                                    val done = withContext(NonCancellable) { installer.install(file, meta, instance, scan, enabled = !scan.isControllerMod) }
                                    if (meta.projectType == ProjectType.RESOURCEPACK && paths != null) {
                                        withContext(NonCancellable + io) { ResourcePacks.enableAdded(paths, instance, done.fileName) }
                                    }
                                    mod = done
                                    cached = null
                                    _state.update { it.copy(installedFile = done.fileName, installedVersionId = meta.versionId, installedUnchecked = false, alsoInstalls = emptyList()) }
                                }
                            }
                        } finally {
                            if (mod == null && !placed) undo(changes, instance)
                        }
                        Triple(mod, placed, changes.failed)
                    }
                } catch (e: InstanceBusyException) {
                    _state.update { it.copy(step = null, stepTitle = null) }
                    _busy.send(e.gameRunning)
                    return@launch
                } finally {
                    withContext(NonCancellable + io) { fetched.values.forEach { it.delete() } }
                }
                val (mod, placed, failed) = outcome
                _state.update { it.copy(step = null, stepTitle = null) }
                if (placed) {
                    _installed.send(Installed(meta.fileName ?: file.name))
                } else if (mod == null) {
                    _state.update { it.copy(blocked = true) }
                } else {
                    cached = null
                    _state.update { it.copy(installedFile = mod.fileName, installedVersionId = meta.versionId, installedUnchecked = false, alsoInstalls = emptyList()) }
                    _installed.send(Installed(mod.fileName))
                }
                if (failed.isNotEmpty()) _requiredFailed.send(failed)
            } catch (e: CancellationException) {
                _state.update { it.copy(step = null, stepTitle = null) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(step = null, stepTitle = null, installFailed = true) }
                _installFailed.trySend(Unit)
            }
        }
    }

    /**
     * Puts [meta] in place of the installed [fileName], as the mods list's Change version does: same on/off state,
     * and the old file goes only once the new one is in.
     */
    private fun switchVersion(instance: Instance, fileName: String, meta: ModMetadata, force: Boolean) {
        val paths = paths ?: return
        job = viewModelScope.launch {
            try {
                _state.update { it.copy(step = InstallStep.DOWNLOADING, blocked = false, installFailed = false) }
                val result = edits.edit(instance.id) {
                    val ctx = contexts.forInstance(instance)
                    val old = ctx.installedMods.firstOrNull { it.fileName == fileName }
                        ?: installer.installed(instance).first { it.fileName == fileName }
                    ModUpdates(repo, installer, paths, io).update(instance, old, meta, force = force, scan = { jar ->
                        _state.update { it.copy(step = InstallStep.CHECKING) }
                        compat.deep(jar, ctx, meta).also { v -> _state.update { it.copy(verdict = v, deepScanned = true, step = InstallStep.INSTALLING) } }
                    })
                }
                _state.update { it.copy(step = null, stepTitle = null) }
                when (result) {
                    is ModUpdateResult.Updated -> {
                        _state.update { it.copy(installedFile = result.mod.fileName, installedVersionId = meta.versionId, installedUnchecked = false) }
                        _installed.send(Installed(result.mod.fileName))
                    }
                    is ModUpdateResult.WontWork -> _state.update { it.copy(blocked = true) }
                }
            } catch (e: InstanceBusyException) {
                _state.update { it.copy(step = null, stepTitle = null) }
                _busy.send(e.gameRunning)
            } catch (e: CancellationException) {
                _state.update { it.copy(step = null, stepTitle = null) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(step = null, stepTitle = null, installFailed = true) }
                _installFailed.trySend(Unit)
            }
        }
    }

    /**
     * [extras] without the libraries [jar] carries inside itself, which stores may still list as required. Read only at
     * install, when the jar is downloaded anyway; a jar that can't be read keeps the full list.
     */
    private suspend fun notCarriedBy(jar: File, extras: List<RequiredMod>): List<RequiredMod> = try {
        if (extras.isEmpty()) extras else required.notCarriedBy(jar, extras)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        extras
    }

    private suspend fun titleOf(projectId: String): String? = try {
        repo.project(projectId).title
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Takes out the required mods added for a mod that wasn't installed, and turns off the ones turned on for it. */
    private suspend fun undo(changes: RequiredChanges, instance: Instance) = withContext(NonCancellable) {
        val stuck = changes.added.filter { (file, _) -> runCatching { installer.remove(instance, file) }.isFailure }.values +
            changes.turnedOn.filter { (file, _) -> runCatching { installer.setEnabled(instance, file, false) }.isFailure }.values
        if (stuck.isNotEmpty()) _notUndone.trySend(stuck.distinct())
    }

    /** Downloads the required mods that need a file; one that fails is left out and reported by [installRequired]. */
    private suspend fun fetchRequired(extras: List<RequiredMod>): Map<RequiredMod, File> {
        val out = mutableMapOf<RequiredMod, File>()
        try {
            for (r in extras) {
                val meta = r.meta ?: continue
                _state.update { it.copy(step = InstallStep.DOWNLOADING, stepTitle = r.title) }
                try {
                    out[r] = installer.fetch(meta)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { out.values.forEach { it.delete() } }
            throw e
        }
        return out
    }

    /**
     * Installs or turns on each required mod in [extras], already in dependency order. A fetched jar is skipped when
     * an installed jar already provides its mod id, and when its scan says it won't work. Returns the titles not
     * installed, and the files added or turned on with their titles, in [changes] as it goes so a cancel can undo
     * them. Runs inside the caller's edit mark.
     */
    private suspend fun installRequired(
        extras: List<RequiredMod>,
        fetched: Map<RequiredMod, File>,
        instance: Instance,
        changes: RequiredChanges,
    ) {
        val (failed, added, turnedOn) = changes
        for (r in extras) {
            try {
                _state.update { it.copy(step = InstallStep.INSTALLING, stepTitle = r.title) }
                r.turnOn?.let {
                    withContext(NonCancellable) { installer.setEnabled(instance, it, true) }
                    turnedOn[it] = r.title
                }
                val meta = r.meta ?: continue
                val file = fetched[r]
                if (file == null) {
                    failed += r.title
                    continue
                }
                val ctx = contexts.forInstance(instance)
                val have = required.alreadyInstalled(file, ctx)
                if (have != null) {
                    if (!have.enabled) {
                        withContext(NonCancellable) { installer.setEnabled(instance, have.fileName, true) }
                        turnedOn[have.fileName] = r.title
                    }
                    continue
                }
                _state.update { it.copy(step = InstallStep.CHECKING) }
                val verdict = compat.deep(file, ctx, meta)
                if (verdict.level == Level.BROKEN) {
                    failed += r.title
                } else {
                    added[withContext(NonCancellable) { installer.install(file, meta, instance, verdict) }.fileName] = r.title
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += r.title
            }
        }
    }

    fun cancel() {
        job?.cancel()
        cached?.delete()
        cached = null
        _state.update { it.copy(blocked = false, step = null, stepTitle = null) }
    }

    private var removing: Job? = null

    fun remove() {
        if (removing?.isActive == true) return
        val instance = _state.value.instance ?: return
        val file = _state.value.installedFile ?: return
        val target = _state.value.dataPackTarget
        removing = viewModelScope.launch {
            try {
                val removed = edits.edit(instance.id, if (target is DataPackTarget.World) EditKind.WORLDS else EditKind.CONTENT) {
                    when {
                        target is DataPackTarget.World && dataPackTargets != null -> withContext(io) {
                            val store = dataPackTargets.worlds(instance.id)
                            store.checkNotInUse(target.folder)
                            store.dataPacks(target.folder).fileOf(file).deleteRecursively()
                        }
                        target != null && dataPackTargets != null ->
                            withContext(io) { PackFiles.fileOf(dataPackTargets.dir(instance.id, target), file)?.delete() ?: true }
                        (type ?: _state.value.selected?.projectType).let { it == ProjectType.RESOURCEPACK || it == ProjectType.SHADER } && paths != null -> {
                            val folder = if ((type ?: _state.value.selected?.projectType) == ProjectType.RESOURCEPACK) {
                                ContentKind.RESOURCE_PACKS.folder
                            } else {
                                ContentKind.SHADER_PACKS.folder
                            }
                            val packFile = withContext(io) { PackFiles.fileOf(File(paths.gameDir(instance.id), folder), file) }
                            if (packFile != null) {
                                withContext(io) { packFile.deleteRecursively() }
                            } else {
                                installer.remove(instance, file)
                                true
                            }
                        }
                        else -> {
                            installer.remove(instance, file)
                            true
                        }
                    }
                }
                if (!removed) {
                    _removeFailed.trySend(Unit)
                    return@launch
                }
            } catch (e: InstanceBusyException) {
                _busy.send(e.gameRunning)
                return@launch
            } catch (e: WorldInUseException) {
                _busy.send(true)
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _removeFailed.trySend(Unit)
                return@launch
            }
            _state.update { it.copy(installedFile = null, installedVersionId = null) }
            _state.value.selected?.let(::loadDependencies)
        }
    }
}
