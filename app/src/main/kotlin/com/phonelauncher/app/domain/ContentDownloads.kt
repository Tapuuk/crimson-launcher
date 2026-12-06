package com.phonelauncher.app.domain

import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.ui.instance.packs.ResourcePacks
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.NoSpaceLeftException
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.isControllerMod
import com.phonelauncher.core.model.CONTROLLER_MOD_CODE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A project the batch didn't install: [reason] says why the scan refused it, [busy] that the instance was busy
 * (see [InstanceBusyException.gameRunning]), [noSpace] that the phone ran out of storage; with none, the download failed.
 */
data class BatchFailure(
    val title: String,
    val reason: CompatReason? = null,
    val busy: Boolean? = null,
    val noSpace: Boolean = false,
)

/** A batch of downloads into one instance; [downloaded] leaves out mods that were already there and only turned on. */
data class ContentBatch(
    val total: Int,
    val done: Int = 0,
    val current: String? = null,
    val failed: List<BatchFailure> = emptyList(),
    val finished: Boolean = false,
    val downloaded: Int = 0,
)

/**
 * Downloads several projects into an instance outside any screen, so leaving Browse doesn't stop them.
 * Mods are checked like on the project page: one whose mod id is already installed is turned on instead,
 * and one the scan says won't work is left out.
 */
@Singleton
class ContentDownloads @Inject constructor(
    private val installer: ModInstaller,
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val modIndex: ModIndex,
    private val sources: ModSources,
    private val edits: ContentEdits,
    @param:AppScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val paths: LauncherPaths? = null,
) {
    private val _batches = MutableStateFlow<Map<String, ContentBatch>>(emptyMap())
    val batches: StateFlow<Map<String, ContentBatch>> = _batches.asStateFlow()

    /** False while the instance already has a batch running. Data packs go into [into] when it is given. */
    fun start(instance: Instance, items: List<RequiredMod>, into: DataPackFolder? = null): Boolean {
        if (_batches.value[instance.id]?.finished == false) return false
        _batches.update { it + (instance.id to ContentBatch(items.size)) }
        scope.launch { run(instance, items, into) }
        return true
    }

    suspend fun installedPacks(instance: Instance, type: ProjectType): Set<String> =
        installer.packs(instance, type).mapNotNull { it.projectId }.toSet()

    fun dismiss(instanceId: String) = _batches.update { b -> b.filterNot { it.key == instanceId && it.value.finished } }

    suspend fun run(instance: Instance, requested: List<RequiredMod>, into: DataPackFolder? = null) {
        val id = instance.id
        _batches.update { it + (id to ContentBatch(requested.size)) }
        // A mod's scan counts what is installed, so a mod it requires goes in first.
        val items = dependenciesFirst(requested)
        val failed = mutableListOf<BatchFailure>()
        var downloaded = 0
        var stoppedBy: BatchFailure? = null
        val fetched = mutableMapOf<RequiredMod, File>()
        try {
            val carried = carriedLibraries(items, fetched)
            items.forEachIndexed { i, item ->
                _batches.update { it + (id to ContentBatch(items.size, i, item.title, failed.toList(), downloaded = downloaded)) }
                val stop = stoppedBy
                if (stop != null) {
                    failed += BatchFailure(item.title, busy = stop.busy, noSpace = stop.noSpace)
                    return@forEachIndexed
                }
                if (item in carried) return@forEachIndexed
                when (val outcome = install(instance, item, into, fetched.remove(item))) {
                    Outcome.Downloaded -> downloaded++
                    Outcome.AlreadyThere -> Unit
                    is Outcome.Failed -> {
                        failed += outcome.failure
                        if (outcome.stopsBatch) stoppedBy = outcome.failure
                    }
                }
            }
        } finally {
            withContext(NonCancellable) { fetched.values.forEach { installer.discard(it) } }
            withContext(NonCancellable) {
                _batches.update { it + (id to ContentBatch(items.size, items.size, null, failed.toList(), finished = true, downloaded = downloaded)) }
            }
        }
    }

    /**
     * The required mods in [items] that a mod in [items] carries inside its own jar, which stores may still list as
     * required. Those mods' jars are downloaded into [fetched] first, since the required mods would install before
     * them. A jar that can't be had or read leaves its required mods in.
     */
    private suspend fun carriedLibraries(items: List<RequiredMod>, fetched: MutableMap<RequiredMod, File>): Set<RequiredMod> {
        val byProject = items.filter { it.meta != null }.associateBy { it.meta!!.projectId }
        val carried = mutableSetOf<RequiredMod>()
        for (item in items) {
            val meta = item.meta?.takeIf { it.downloadUrl != null && (it.projectType == null || it.projectType == ProjectType.MOD) } ?: continue
            val needs = meta.dependencies.filter { it.kind == DependencyKind.REQUIRED }.mapNotNull { byProject[it.projectId] }
            if (needs.isEmpty()) continue
            try {
                val jar = installer.fetch(meta).also { fetched[item] = it }
                carried += needs - RequiredMods(sources.of(meta.source), modIndex).notCarriedBy(jar, needs).toSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return carried
    }

    private sealed interface Outcome {
        data object Downloaded : Outcome
        data object AlreadyThere : Outcome

        /** [stopsBatch] when the game or an install is running or storage is full, which the rest of the batch would run into too. */
        data class Failed(val failure: BatchFailure, val stopsBatch: Boolean = false) : Outcome
    }

    /**
     * Downloads and scans run unmarked; only the change to the instance's folders runs through [ContentEdits], so
     * Play waits for a file move rather than a whole download.
     */
    private suspend fun install(
        instance: Instance,
        item: RequiredMod,
        into: DataPackFolder?,
        prefetched: File? = null,
        addingUnlisted: Boolean = true,
    ): Outcome {
        var file: File? = prefetched
        return try {
            item.turnOn?.let { name -> marked(instance.id) { installer.setEnabled(instance, name, true) } }
            val meta = item.meta ?: return Outcome.AlreadyThere
            if (meta.downloadUrl == null) return Outcome.Failed(BatchFailure(item.title))
            if (file == null) file = installer.fetch(meta)
            val verdict = if (meta.projectType == null || meta.projectType == ProjectType.MOD) {
                val ctx = contexts.forInstance(instance)
                val have = RequiredMods(sources.of(meta.source), modIndex).alreadyInstalled(file, ctx)
                if (have != null) {
                    if (!have.enabled) marked(instance.id) { installer.setEnabled(instance, have.fileName, true) }
                    return Outcome.AlreadyThere
                }
                var v = compat.deep(file, ctx, meta)
                if (v.level == Level.BROKEN && addingUnlisted && addUnlisted(instance, v, into)) v = compat.deep(file, contexts.forInstance(instance), meta)
                if (v.level == Level.BROKEN && !v.installsTurnedOff) {
                    return Outcome.Failed(BatchFailure(item.title, v.reasons.firstOrNull { it.level == Level.BROKEN } ?: v.reasons.firstOrNull()))
                }
                v
            } else {
                null
            }
            val cached = file
            marked(instance.id) {
                if (into != null && meta.projectType == ProjectType.DATAPACK) {
                    installer.installDataPack(cached, meta, instance, into)
                } else {
                    val installed = installer.install(cached, meta, instance, verdict, enabled = !verdict.isControllerMod)
                    // Asked for by name, so it's enabled like picking it on the game's pack screen.
                    if (meta.projectType == ProjectType.RESOURCEPACK && paths != null) {
                        withContext(io) { ResourcePacks.enableAdded(paths, instance, installed.fileName) }
                    }
                }
            }
            file = null
            Outcome.Downloaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: InstanceBusyException) {
            Outcome.Failed(BatchFailure(item.title, busy = e.gameRunning), stopsBatch = !e.alreadyEditing)
        } catch (_: NoSpaceLeftException) {
            Outcome.Failed(BatchFailure(item.title, noSpace = true), stopsBatch = true)
        } catch (e: Exception) {
            Outcome.Failed(BatchFailure(item.title))
        } finally {
            file?.let { f -> withContext(NonCancellable) { installer.discard(f) } }
        }
    }

    /**
     * Mods a jar requires by mod id that its store page doesn't list, like Fabric API for Jade, installed from Modrinth
     * when nothing else stops the jar. True when one was.
     */
    private suspend fun addUnlisted(instance: Instance, verdict: CompatVerdict, into: DataPackFolder?): Boolean {
        val broken = verdict.reasons.filter { it.level == Level.BROKEN }
        val ids = broken.mapNotNull { r -> r.args[CompatReason.MISSING_MOD_ID]?.takeIf { r.code == MISSING_DEPENDENCY } }
        if (ids.isEmpty() || ids.size != broken.size) return false
        val ctx = contexts.forInstance(instance)
        val required = RequiredMods(sources.of(ModSource.MODRINTH), modIndex)
        var added = false
        for (id in ids.distinct()) {
            val item = required.byModId(id, ctx) ?: continue
            val meta = item.meta ?: continue
            val jar = try {
                installer.fetch(meta)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            var handoff = false
            try {
                if (!required.declares(jar, id)) continue
                dependenciesFirst(required.resolve(meta, ctx)).forEach { install(instance, it, into, addingUnlisted = false) }
                handoff = true
                if (install(instance, item, into, jar, addingUnlisted = false) == Outcome.Downloaded) added = true
            } finally {
                if (!handoff) withContext(NonCancellable) { installer.discard(jar) }
            }
        }
        return added
    }

    /** Another page holds the instance's mark through its scans, so that is waited out for a few seconds. */
    private suspend fun <T> marked(instanceId: String, block: suspend () -> T): T {
        for (wait in RETRY_DELAYS_MS) {
            try {
                return edits.edit(instanceId, block = block)
            } catch (e: InstanceBusyException) {
                if (!e.alreadyEditing) throw e
                delay(wait)
            }
        }
        return edits.edit(instanceId, block = block)
    }

    private companion object {
        val RETRY_DELAYS_MS = listOf(250L, 500L, 1_000L, 1_500L, 2_000L)
        const val MISSING_DEPENDENCY = "missing_dependency"
    }
}

/** A controller mod with nothing else wrong goes in turned off instead of being refused. */
internal val CompatVerdict.installsTurnedOff: Boolean
    get() = isControllerMod && reasons.none { it.level == Level.BROKEN && it.code != CONTROLLER_MOD_CODE }
