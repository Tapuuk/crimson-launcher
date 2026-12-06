package com.phonelauncher.app.work

import javax.inject.Provider
import com.phonelauncher.app.launch.ContentEdits
import android.content.Context
import android.os.storage.StorageManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.NewerBuild
import com.phonelauncher.app.domain.OffStep
import com.phonelauncher.app.domain.WontStart
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.core.model.InstallFailure
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModpackPlan
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The Minecraft version and loader a Version page change moves an instance to; a null loader version means the newest. */
@Serializable
data class VersionTarget(val minecraftVersion: String, val loader: Loader, val loaderVersion: String?) {
    fun applyTo(instance: Instance) = instance.copy(minecraftVersion = minecraftVersion, loader = loader, loaderVersion = loaderVersion)
}

sealed interface InstallStatus {
    data class Running(val progress: InstallProgress?) : InstallStatus
    /**
     * [goneNames] are the first of [goneFiles] files left out because their download site no longer has them;
     * [unavailableNames] the first of [unavailableFiles] a Prism or MultiMC pack lists that were only on CurseForge.
     */
    data class Done(
        val instanceId: String?,
        val goneFiles: Int = 0,
        val goneNames: List<String> = emptyList(),
        val turnedOff: List<String> = emptyList(),
        val deleted: List<String> = emptyList(),
        val unavailableFiles: Int = 0,
        val unavailableNames: List<String> = emptyList(),
        val wontStart: List<WontStart> = emptyList(),
        val newerBuilds: List<NewerBuild> = emptyList(),
        val offSteps: List<OffStep> = emptyList(),
        val offCount: Int = 0,
    ) : InstallStatus
    data class Failed(val message: String?, val failure: InstallFailure? = null) : InstallStatus
    data object Cancelled : InstallStatus
}

class ModpackBusyException(message: String) : IllegalStateException(message)

class GameRunningException(message: String) : IllegalStateException(message)

class NotEnoughSpaceException(val neededBytes: Long, val freeBytes: Long) : IOException("Needs $neededBytes bytes, $freeBytes free") {
    companion object {
        /**
         * Null when [allocatable] covers [bytes]. Otherwise the message shows the phone's [usable] free space, and a need
         * raised by what Android keeps back for itself, so the gap between them is what has to be freed.
         */
        fun unless(bytes: Long, allocatable: Long, usable: Long): NotEnoughSpaceException? =
            if (allocatable >= bytes) null else NotEnoughSpaceException(usable + bytes - allocatable, usable)
    }
}

/** Read side of the instance installs, for screens that only show them. */
fun interface RunningInstalls {
    /** Progress of every running instance install, by instance id. */
    fun runningInstances(): Flow<Map<String, InstallProgress?>>
}

/** Starts long installs as WorkManager jobs, so they survive leaving the screen or the app. */
@Singleton
class InstallWork @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val paths: LauncherPaths,
    private val gate: DownloadGate,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val edits: Provider<ContentEdits>,
) : RunningInstalls {
    private val wm get() = WorkManager.getInstance(context)
    internal val modpackRoot get() = paths.cacheDir.resolve("work").resolve("modpack")
    private val updateRoot get() = paths.cacheDir.resolve("work").resolve("modpack-update")
    private val modpackSlot = OneAtATime()

    /**
     * Installs or repairs [instanceId]; [deleteOnFailure] removes the instance if the install fails or is cancelled.
     * With a [target], the instance moves to that Minecraft version and loader once the install succeeds, and its
     * mods are checked again. Refused while the game runs or its modpack is updating.
     */
    suspend fun installInstance(instanceId: String, deleteOnFailure: Boolean, target: VersionTarget? = null) {
        if (!gate.check()) throw SignInNeededException()
        if (gameRunning(instanceId)) throw GameRunningException(context.getString(R.string.install_game_running))
        if (unfinished(updateName(instanceId))) throw ModpackBusyException(context.getString(R.string.install_update_busy))
        ensureSpace(instanceBytes())
        val input = workDataOf(
            WorkKeys.INSTANCE_ID to instanceId,
            WorkKeys.DELETE_ON_FAILURE to deleteOnFailure,
            WorkKeys.TARGET to target?.let { workJson.encodeToString(VersionTarget.serializer(), it) },
        )
        val request = OneTimeWorkRequestBuilder<InstanceInstallWorker>()
            .setInputData(input)
            .addTag(TAG_INSTANCE)
            .addTag(instanceTag(instanceId))
            .build()
        UserCancels.clear(instanceName(instanceId))
        wm.enqueueUniqueWork(instanceName(instanceId), ExistingWorkPolicy.KEEP, request).await()
    }

    fun instance(instanceId: String): Flow<InstallStatus?> =
        wm.getWorkInfosForUniqueWorkFlow(instanceName(instanceId)).map { it.lastOrNull()?.toStatus() }

    override fun runningInstances(): Flow<Map<String, InstallProgress?>> =
        wm.getWorkInfosByTagFlow(TAG_INSTANCE).map { infos ->
            infos.filter { !it.state.isFinished }.mapNotNull { info ->
                val id = info.tags.firstOrNull { it.startsWith(INSTANCE_TAG_PREFIX) }?.removePrefix(INSTANCE_TAG_PREFIX) ?: return@mapNotNull null
                id to info.progressOrNull()
            }.toMap()
        }

    fun cancelInstance(instanceId: String) = cancel(context, instanceName(instanceId))

    /** Moves [pack] into a work folder and starts the install. One modpack installs at a time. */
    suspend fun installModpack(plan: ModpackPlan, pack: File, skip: Set<String>, config: InstanceSettings) {
        if (!gate.check()) throw SignInNeededException()
        modpackSlot.startUnlessBusy(::modpackUnfinished) { startModpack(plan, pack, skip, config) }
            ?: throw ModpackBusyException(context.getString(R.string.install_modpack_busy))
    }

    private suspend fun startModpack(plan: ModpackPlan, pack: File, skip: Set<String>, config: InstanceSettings) {
        val packBytes = plan.entries.filter { it.path !in skip }.sumOf { it.meta.sizeBytes ?: 0L }
        ensureSpace(instanceBytes() + packBytes + withContext(io) { pack.length() })
        val dir = withContext(io) {
            modpackRoot.deleteRecursively()
            paths.cacheDir.resolve(PACK_FILES_CACHE).deleteRecursively()
            val dir = modpackRoot.resolve(UUID.randomUUID().toString()).apply { mkdirs() }
            val target = File(dir, PACK_FILE)
            if (!pack.renameTo(target)) pack.copyTo(target, overwrite = true)
            File(dir, JOB_FILE).writeText(workJson.encodeToString(ModpackJob.serializer(), ModpackJob(plan, skip, config)))
            dir
        }
        val request = OneTimeWorkRequestBuilder<ModpackInstallWorker>()
            .setInputData(workDataOf(WorkKeys.WORK_DIR to dir.path))
            .addTag(TAG_MODPACK)
            .build()
        UserCancels.clear(MODPACK_NAME)
        wm.enqueueUniqueWork(MODPACK_NAME, ExistingWorkPolicy.KEEP, request).await()
    }

    /**
     * Starts the modpack install again from the work folder a failed one kept, so files it already downloaded are not fetched
     * again. False when there is nothing to resume.
     */
    suspend fun retryModpack(): Boolean {
        if (!gate.check()) throw SignInNeededException()
        val dir = withContext(io) {
            modpackRoot.listFiles()?.filter { File(it, JOB_FILE).isFile && File(it, PACK_FILE).isFile }?.maxByOrNull { it.lastModified() }
        } ?: return false
        return modpackSlot.startUnlessBusy(::modpackUnfinished) {
            val request = OneTimeWorkRequestBuilder<ModpackInstallWorker>()
                .setInputData(workDataOf(WorkKeys.WORK_DIR to dir.path))
                .addTag(TAG_MODPACK)
                .build()
            UserCancels.clear(MODPACK_NAME)
            wm.enqueueUniqueWork(MODPACK_NAME, ExistingWorkPolicy.KEEP, request).await()
        }?.let { true } ?: throw ModpackBusyException(context.getString(R.string.install_modpack_busy))
    }

    /**
     * Updates the managed pack of [instanceId] to the Modrinth version [versionId], or to [pack], a file the user picked
     * that is moved into the work folder. Runs as work so leaving the page doesn't stop it halfway. False when an update
     * of the instance is already waiting or running; [pack] then stays where it is.
     */
    suspend fun updateModpack(instanceId: String, versionId: String?, pack: File?): Boolean {
        if (!gate.check()) throw SignInNeededException()
        if (gameRunning(instanceId)) throw GameRunningException(context.getString(R.string.modpack_update_game_running))
        if (unfinished(instanceName(instanceId))) throw ModpackBusyException(context.getString(R.string.modpack_update_install_busy))
        val name = updateName(instanceId)
        if (unfinished(name)) return false
        ensureSpace(LATER_INSTALL_BYTES)
        val dir = withContext(io) {
            val dir = updateRoot.resolve(instanceId).apply { deleteRecursively(); mkdirs() }
            pack?.let { if (!it.renameTo(File(dir, PACK_FILE))) it.copyTo(File(dir, PACK_FILE), overwrite = true) }
            dir
        }
        val request = OneTimeWorkRequestBuilder<ModpackUpdateWorker>()
            .setInputData(workDataOf(WorkKeys.INSTANCE_ID to instanceId, WorkKeys.VERSION_ID to versionId, WorkKeys.WORK_DIR to dir.path))
            .addTag(TAG_INSTANCE)
            .addTag(instanceTag(instanceId))
            .build()
        UserCancels.clear(name)
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        return true
    }

    private suspend fun gameRunning(instanceId: String): Boolean = edits.get().gameRunning(instanceId)

    fun modpackUpdate(instanceId: String): Flow<InstallStatus?> =
        wm.getWorkInfosForUniqueWorkFlow(updateName(instanceId)).map { it.lastOrNull()?.toStatus() }

    fun cancelModpackUpdate(instanceId: String) = cancel(context, updateName(instanceId))

    fun modpack(): Flow<InstallStatus?> =
        wm.getWorkInfosForUniqueWorkFlow(MODPACK_NAME).map { it.lastOrNull()?.toStatus() }

    fun cancelModpack() = cancel(context, MODPACK_NAME)

    /** Removes the modpack work folder once no modpack install is waiting or running. */
    suspend fun cleanUpModpack(keepResumable: Boolean = false) {
        modpackSlot.startUnlessBusy(::modpackUnfinished) {
            withContext(io) {
                val kept = if (keepResumable) modpackRoot.listFiles()?.filter { File(it, RESUME_FILE).isFile }.orEmpty() else emptyList()
                modpackRoot.listFiles()?.filter { it !in kept }?.forEach { it.deleteRecursively() }
                if (kept.isEmpty()) {
                    modpackRoot.deleteRecursively()
                    paths.cacheDir.resolve(PACK_FILES_CACHE).deleteRecursively()
                }
            }
        }
    }

    private suspend fun modpackUnfinished(): Boolean = unfinished(MODPACK_NAME)

    private suspend fun unfinished(name: String): Boolean =
        wm.getWorkInfosForUniqueWorkFlow(name).first().any { !it.state.isFinished }

    private suspend fun instanceBytes(): Long = withContext(io) {
        val haveAssets = paths.assetsDir.resolve("objects").list()?.isNotEmpty() == true
        if (haveAssets) LATER_INSTALL_BYTES else FIRST_INSTALL_BYTES
    }

    /** Asks Android to clear other apps' caches if needed; throws when the space can't be had. */
    private suspend fun ensureSpace(bytes: Long) = withContext(io) {
        val sm = context.getSystemService(StorageManager::class.java)
        val dir = paths.root.apply { mkdirs() }
        val uuid = sm.getUuidForPath(dir)
        NotEnoughSpaceException.unless(bytes, sm.getAllocatableBytes(uuid), dir.usableSpace)?.let { throw it }
        sm.allocateBytes(uuid, bytes)
    }

    private fun WorkInfo.progressOrNull(): InstallProgress? =
        progress.getString(WorkKeys.PROGRESS)?.let { runCatching { workJson.decodeFromString(InstallProgress.serializer(), it) }.getOrNull() }

    private fun WorkInfo.toStatus(): InstallStatus = when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> InstallStatus.Running(progressOrNull())
        WorkInfo.State.SUCCEEDED -> InstallStatus.Done(
            outputData.getString(WorkKeys.INSTANCE_ID),
            outputData.getInt(WorkKeys.GONE_COUNT, 0),
            outputData.getStringArray(WorkKeys.GONE_NAMES)?.toList().orEmpty(),
            outputData.getStringArray(WorkKeys.TURNED_OFF)?.toList().orEmpty(),
            outputData.getStringArray(WorkKeys.DELETED)?.toList().orEmpty(),
            outputData.getInt(WorkKeys.UNAVAILABLE_COUNT, 0),
            outputData.getStringArray(WorkKeys.UNAVAILABLE_NAMES)?.toList().orEmpty(),
            outputData.getStringArray(WorkKeys.WONT_START)?.mapNotNull(WontStart::decode).orEmpty(),
            outputData.getStringArray(WorkKeys.NEWER_BUILDS)?.mapNotNull(NewerBuild::decode).orEmpty(),
            outputData.getStringArray(WorkKeys.OFF_STEPS)?.mapNotNull(OffStep::decode).orEmpty(),
            outputData.getInt(WorkKeys.OFF_COUNT, 0),
        )
        WorkInfo.State.FAILED -> InstallStatus.Failed(
            outputData.getString(WorkKeys.ERROR),
            outputData.getString(WorkKeys.FAILURE)?.let { runCatching { workJson.decodeFromString(InstallFailure.serializer(), it) }.getOrNull() },
        )
        WorkInfo.State.CANCELLED -> InstallStatus.Cancelled
    }

    companion object {
        const val PACK_FILE = "pack"
        const val JOB_FILE = "job.json"

        /** Marks a work folder a network failure kept for Try again, so the idle cleanup leaves it. */
        const val RESUME_FILE = "resume"
        /** Holds the id of the game a modpack install created, so a killed install's game can be removed. */
        const val CREATED_FILE = "created"
        const val MODPACK_NAME = "modpack-install"
        /** Where a failed modpack install keeps its downloaded files, under the launcher cache (see PackFileCache). */
        private const val PACK_FILES_CACHE = "pack-files"
        const val TAG_INSTANCE = "instance-install"
        const val TAG_MODPACK = "modpack-install"
        private const val INSTANCE_TAG_PREFIX = "instance:"
        private const val FIRST_INSTALL_BYTES = 1_200L * 1024 * 1024
        private const val LATER_INSTALL_BYTES = 400L * 1024 * 1024

        fun instanceName(instanceId: String) = "instance-install-$instanceId"
        fun updateName(instanceId: String) = "modpack-update-$instanceId"

        /** Cancels the unique work [name] as the user's choice, so its worker removes what it made. */
        fun cancel(context: Context, name: String) {
            UserCancels.mark(name)
            WorkManager.getInstance(context).cancelUniqueWork(name)
        }
        private fun instanceTag(instanceId: String) = INSTANCE_TAG_PREFIX + instanceId
    }
}

/**
 * Unique work names the user cancelled. Workers on API 31+ also see the stop reason; this covers
 * older releases, where a system stop and a user cancel look the same to the worker.
 */
internal object UserCancels {
    private val names = ConcurrentHashMap.newKeySet<String>()
    fun mark(name: String) { names += name }
    fun clear(name: String) { names -= name }
    fun has(name: String) = name in names
}
