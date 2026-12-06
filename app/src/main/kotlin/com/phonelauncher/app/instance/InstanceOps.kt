package com.phonelauncher.app.instance

import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.work.RunningInstalls
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** What Copy takes along besides the instance's settings, loader and icon. All on by default, as in Prism. */
data class CopyParts(
    val worlds: Boolean = true,
    val gameOptions: Boolean = true,
    val resourcePacks: Boolean = true,
    val shaderPacks: Boolean = true,
    val screenshots: Boolean = true,
    val servers: Boolean = true,
    val mods: Boolean = true,
)

data class PendingDelete(val id: String, val name: String)

sealed interface OpsEvent {
    /** The game is running, the instance is installing or updating, or a copy or delete is using it. */
    data object Busy : OpsEvent
    data object NoSpace : OpsEvent
    data object Failed : OpsEvent
}

enum class OpsResult { DONE, BUSY, FAILED }

/**
 * Rename, Copy and Delete for an instance, under [ContentEdits]' lock, so each refuses while the game runs, an install
 * runs or another change holds the instance, and Play waits for them. A copy holds its source for the whole copy and
 * is built in a staging folder, so it only becomes an instance once it is complete. Delete holds the instance from
 * [requestDelete] until [undoDelete], [commitDelete] or the end of the undo window, and across the delete itself.
 */
@Singleton
class InstanceOps @Inject constructor(
    private val instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val launcher: LaunchController,
    private val installs: RunningInstalls,
    private val edits: ContentEdits,
    private val shortcuts: ShortcutSync,
    @param:AppScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val _pending = MutableStateFlow<List<PendingDelete>>(emptyList())

    /** Instances deleted from the UI that can still be undone; they stay on disk until then. */
    val pending: StateFlow<List<PendingDelete>> = _pending.asStateFlow()

    private val _events = MutableSharedFlow<OpsEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<OpsEvent> = _events

    /** Each pending delete's answer: true deletes, false undoes. */
    private val decisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val activeStages: MutableSet<String> = ConcurrentHashMap.newKeySet()

    internal var freeSpace: (File) -> Long = { it.usableSpace }

    private suspend fun inUse(instanceId: String): Boolean =
        edits.isHeld(instanceId) ||
            launcher.isRunning(instanceId) ||
            instanceId in installs.runningInstances().first() ||
            modpackBusy(instanceId)

    /** An unfinished modpack update, or a modpack install still building this instance. */
    private suspend fun modpackBusy(instanceId: String): Boolean =
        withContext(io) { DefaultModpackImporter.pendingUpdate(paths, instanceId) } != null ||
            instances.get(instanceId)?.let { !it.installed && it.modpackSource != null } == true

    suspend fun busy(instanceId: String): Boolean = inUse(instanceId)

    /** False, with a Busy event, when [busy]; checked before a dialog opens so nothing typed gets refused. */
    suspend fun free(instanceId: String): Boolean {
        if (!busy(instanceId)) return true
        _events.tryEmit(OpsEvent.Busy)
        return false
    }

    suspend fun rename(instanceId: String, name: String): OpsResult = locked(instanceId) {
        val instance = instances.get(instanceId) ?: return@locked OpsResult.FAILED
        val renamed = instance.copy(name = name.trim())
        instances.update(renamed)
        withContext(io) { shortcuts.renamed(renamed) }
        OpsResult.DONE
    }

    suspend fun copy(instanceId: String, name: String, parts: CopyParts): Instance? {
        var copied: Instance? = null
        val result = locked(instanceId) {
            val source = instances.get(instanceId) ?: return@locked OpsResult.FAILED
            val stage = File(stagingDir(), UUID.randomUUID().toString())
            activeStages += stage.name
            try {
                if (!withContext(io) { stageCopy(paths.gameDir(source.id), stage, parts) }) {
                    _events.tryEmit(OpsEvent.NoSpace)
                    return@locked OpsResult.FAILED
                }
                copied = publish(source, stage, name)
                OpsResult.DONE
            } finally {
                withContext(NonCancellable + io) { stage.deleteRecursively() }
                activeStages -= stage.name
            }
        }
        return if (result == OpsResult.DONE) copied else null
    }

    /** Turns a finished stage into an instance: the row, then the whole folder in one rename. */
    private suspend fun publish(source: Instance, stage: File, name: String): Instance {
        val target = instances.create(name.trim(), source.minecraftVersion, source.loader, source.loaderVersion, source.modpackSource)
        try {
            edits.edit(target.id) { withContext(io) {
                val dir = paths.gameDir(target.id)
                dir.deleteRecursively()
                dir.parentFile?.mkdirs()
                if (!stage.renameTo(dir)) throw IOException("Could not move the copy into place")
            } }
            val done = target.copy(
                javaMajorVersion = source.javaMajorVersion,
                installed = source.installed,
                settings = source.settings,
                icon = source.icon,
                iconFrame = source.iconFrame,
            )
            instances.update(done)
            return done
        } catch (e: Throwable) {
            withContext(NonCancellable) { instances.delete(target.id) }
            throw e
        }
    }

    /** Runs [block] on the app scope, so leaving the screen doesn't cut a copy short. */
    fun inBackground(block: suspend InstanceOps.() -> Unit) {
        scope.launch { block() }
    }

    /**
     * Hides the instance and holds it until Undo, [commitDelete] or the end of the undo window, whichever comes first.
     * The window runs on the app scope, so leaving Home doesn't stop it. False when it can't be deleted right now.
     */
    suspend fun requestDelete(instanceId: String): Boolean {
        val instance = instances.get(instanceId) ?: return false
        if (!free(instanceId)) return false
        val decision = CompletableDeferred<Boolean>()
        if (decisions.putIfAbsent(instanceId, decision) != null) {
            _events.tryEmit(OpsEvent.Busy)
            return false
        }
        val held = CompletableDeferred<Boolean>()
        scope.launch {
            var deleted = false
            try {
                locked(instanceId) {
                    val marker = File(paths.gameDir(instanceId), PENDING_MARKER)
                    withContext(io) { runCatching { marker.parentFile?.mkdirs(); marker.createNewFile() } }
                    _pending.update { list -> list + PendingDelete(instanceId, instance.name) }
                    held.complete(true)
                    if (withTimeoutOrNull(UNDO_WINDOW_MS) { decision.await() } != false) {
                        delete(instanceId)
                        deleted = true
                    } else {
                        withContext(NonCancellable + io) { marker.delete() }
                    }
                    OpsResult.DONE
                }
            } finally {
                decisions.remove(instanceId)
                _pending.update { list -> list.filterNot { it.id == instanceId } }
                held.complete(false)
            }
            if (deleted) shortcuts.retire(instanceId)
        }
        return held.await()
    }

    fun undoDelete(instanceId: String) {
        decisions[instanceId]?.complete(false)
    }

    /** Deletes now instead of at the end of the undo window. */
    fun commitDelete(instanceId: String) {
        decisions[instanceId]?.complete(true)
    }

    private suspend fun delete(instanceId: String) {
        // Marks the folder first, so a kill between the row and the files leaves something startup can finish.
        val marker = File(paths.gameDir(instanceId), DELETE_MARKER)
        withContext(io) { runCatching { marker.createNewFile() } }
        try {
            instances.delete(instanceId)
        } catch (e: Exception) {
            withContext(NonCancellable + io) { marker.delete() }
            throw e
        }
    }

    /**
     * For startup: drops copies a kill left unfinished, finishes deletes a kill caught inside the undo window, and
     * removes the files of deletes that removed the row but not the folder.
     */
    suspend fun cleanUpAfterKill() = withContext(io) {
        stagingDir().listFiles()?.filter { it.name !in activeStages }?.forEach { it.deleteRecursively() }
        for (dir in paths.instancesDir.listFiles().orEmpty()) {
            val id = dir.name
            if (decisions.containsKey(id)) continue
            val pending = runCatching { File(paths.gameDir(id), PENDING_MARKER) }.getOrNull()
            if (pending != null && pending.exists() && instances.get(id) != null) {
                if (locked(id) { delete(id); OpsResult.DONE } == OpsResult.DONE) shortcuts.retire(id)
            }
            val marker = runCatching { File(paths.gameDir(id), DELETE_MARKER) }.getOrNull()
            if (marker == null || !marker.exists() || decisions.containsKey(id)) continue
            if (instances.get(id) != null) {
                marker.delete()
            } else {
                dir.deleteRecursively()
                paths.sessionsDir(id).deleteRecursively()
            }
        }
    }

    /** Runs [block] under [ContentEdits.edit]; refused with a Busy event while anything else has the instance. */
    private suspend fun locked(instanceId: String, block: suspend () -> OpsResult): OpsResult = try {
        edits.edit(instanceId) {
            if (modpackBusy(instanceId)) {
                _events.tryEmit(OpsEvent.Busy)
                OpsResult.BUSY
            } else {
                block()
            }
        }
    } catch (e: InstanceBusyException) {
        _events.tryEmit(OpsEvent.Busy)
        OpsResult.BUSY
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _events.tryEmit(OpsEvent.Failed)
        OpsResult.FAILED
    }

    private fun stagingDir() = File(paths.cacheDir, "instance-copies")

    /** False, having copied nothing, when the copy wouldn't fit. */
    private suspend fun stageCopy(from: File, to: File, parts: CopyParts): Boolean {
        val skip = skipped(parts)
        val top = from.listFiles().orEmpty().filter { it.name !in skip && !isLink(it) }
        if (!to.mkdirs()) throw IOException("Could not create $to")
        if (freeSpace(to) < top.sumOf { sizeOf(it) } + SPACE_MARGIN) return false
        top.forEach { copyTree(it, File(to, it.name)) }
        return true
    }

    private fun skipped(parts: CopyParts) = buildSet {
        addAll(ALWAYS_SKIPPED)
        if (!parts.worlds) addAll(listOf("saves", "backups"))
        if (!parts.gameOptions) addAll(listOf("options.txt", "optionsof.txt", "optionsshaders.txt"))
        if (!parts.resourcePacks) add("resourcepacks")
        if (!parts.shaderPacks) add("shaderpacks")
        if (!parts.screenshots) add("screenshots")
        if (!parts.servers) addAll(listOf("servers.dat", "servers.dat_old"))
        if (!parts.mods) add("mods")
    }

    // Links are left out, as the exporter does, so a copy never reaches outside the instance folder.
    private fun isLink(file: File) = Files.isSymbolicLink(file.toPath())

    private fun sizeOf(file: File): Long = when {
        isLink(file) -> 0
        file.isDirectory -> file.listFiles().orEmpty().sumOf { sizeOf(it) }
        else -> file.length()
    }

    private suspend fun copyTree(from: File, to: File) {
        coroutineContext.ensureActive()
        if (isLink(from)) return
        if (from.isDirectory) {
            to.mkdirs()
            from.listFiles()?.forEach { copyTree(it, File(to, it.name)) }
        } else if (from.isFile) {
            from.copyTo(to, overwrite = true)
        }
    }

    internal companion object {
        const val DELETE_MARKER = ".deleting"
        const val PENDING_MARKER = ".delete-pending"

        /** As long as the Snackbar's Long duration. */
        const val UNDO_WINDOW_MS = 10_000L
        const val SPACE_MARGIN = 64L * 1024 * 1024

        /** Logs, crash reports and update leftovers belong to the original; the copy writes its own instance.json. */
        val ALWAYS_SKIPPED = setOf("logs", "crash-reports", "instance.json", "modpack-backups", "modpack-update.json", DELETE_MARKER, PENDING_MARKER)
    }
}
