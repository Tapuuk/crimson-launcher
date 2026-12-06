package com.phonelauncher.app.work

import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.content.modpack.UpdateReport
import com.phonelauncher.app.launch.ContentEdits
import com.phonelauncher.app.launch.InstanceBusyException
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.NewInstanceDefaultsApplier
import com.phonelauncher.app.domain.InstallScan
import com.phonelauncher.app.domain.ModRecheck
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.core.model.InstallFailure
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.ModpackPlan
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

internal val workJson = Json { ignoreUnknownKeys = true }

internal object WorkKeys {
    const val PROGRESS = "progress"
    const val ERROR = "error"
    const val INSTANCE_ID = "instanceId"
    const val DELETE_ON_FAILURE = "deleteOnFailure"
    const val WORK_DIR = "workDir"
    const val TURNED_OFF = "turnedOff"
    const val DELETED = "deleted"
    const val GONE_COUNT = "gone_count"
    const val GONE_NAMES = "gone_names"
    const val UNAVAILABLE_COUNT = "unavailable_count"
    const val UNAVAILABLE_NAMES = "unavailable_names"
    const val WONT_START = "wont_start"
    const val NEWER_BUILDS = "newer_builds"
    const val OFF_STEPS = "off_steps"
    const val OFF_COUNT = "off_count"
    const val VERSION_ID = "versionId"
    const val TARGET = "target"
    const val FAILURE = "failure"
}

private const val MAX_GONE_NAMES = 10
private const val MAX_OFF_STEPS = 40

/** What a modpack worker needs besides the pack file; written next to it in the work folder. */
@Serializable
internal data class ModpackJob(val plan: ModpackPlan, val skip: Set<String>, val config: InstanceSettings)

/** Shared progress, notification and cancel handling for the install workers. */
abstract class InstallWorkerBase(
    context: Context,
    params: WorkerParameters,
    private val startup: Startup,
    private val changes: GameFilesChanges,
    private val gate: DownloadGate,
) : CoroutineWorker(context, params) {
    private var last: InstallProgress? = null
    private var lastSentAt = 0L
    private val notifications = NotificationThrottle()

    private var foregroundDenied = false
    private var lastForegroundTry = 0L

    protected abstract val title: String

    /** The unique work name this worker runs under. */
    protected abstract val uniqueName: String

    override suspend fun getForegroundInfo(): ForegroundInfo =
        InstallNotifications.foregroundInfo(applicationContext, id, title, last)

    final override suspend fun doWork(): Result {
        startup.awaitMaintenance()
        val kind = this::class.java.simpleName
        LauncherLog.i("install", "$kind started")
        // Checked here too, so a work request that skipped InstallWork still downloads nothing.
        val result = if (!gate.check()) {
            LauncherLog.w("install", "$kind refused: no account may download game files")
            refused()
        } else {
            promote()
            run().also { changes.changed() }
        }
        // Only failure() sets ERROR, and Result.Failure itself is restricted API.
        val error = result.outputData.getString(WorkKeys.ERROR)
        if (error != null) LauncherLog.e("install", "$kind failed: $error") else LauncherLog.i("install", "$kind finished")
        return result
    }

    /**
     * Runs the worker as a foreground service. Android 12+ refuses that while the app is in the
     * background; the install then keeps going as plain work, and later progress updates try again.
     */
    private suspend fun promote() {
        lastForegroundTry = System.currentTimeMillis()
        try {
            setForeground(getForegroundInfo())
            foregroundDenied = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                foregroundDenied = true
            } else {
                Log.w(TAG, "Could not show the install notification", e)
            }
        }
    }

    /** True when the user cancelled this work, as opposed to Android stopping it. */
    protected fun cancelledByUser(): Boolean =
        UserCancels.has(uniqueName) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP)

    protected abstract suspend fun run(): Result

    /** Cleans up after an install that was refused before it started. */
    protected open suspend fun refused(): Result = failure(applicationContext.getString(R.string.install_failed_signin))

    /** Collects [flow], reporting progress; returns the last value, or throws its error. */
    protected suspend fun follow(flow: Flow<InstallProgress>): InstallProgress {
        var end: InstallProgress? = null
        var loggedStep: String? = null
        flow.collect { p ->
            end = p
            last = p
            if (p.stepCode != loggedStep) {
                loggedStep = p.stepCode
                LauncherLog.i("install", p.step.ifBlank { p.stepCode })
            }
            val now = System.currentTimeMillis()
            if (p.error == null && (p.finished || now - lastSentAt >= PROGRESS_INTERVAL_MS)) {
                lastSentAt = now
                setProgress(workDataOf(WorkKeys.PROGRESS to workJson.encodeToString(InstallProgress.serializer(), p)))
            }
            if (p.error == null && notifications.shouldPost(p, now) && (!foregroundDenied || now - lastForegroundTry >= FOREGROUND_RETRY_MS)) {
                promote()
            }
        }
        val done = end ?: throw InstallFailed(applicationContext.getString(R.string.install_failed_generic))
        done.error?.let {
            Log.w(TAG, "Install failed: $it")
            LauncherLog.w("install", "Install step failed: $it")
            val failure = done.failure
            throw InstallFailed(failure?.let { f -> FailureText.cause(applicationContext, f) } ?: FailureText.message(applicationContext, done.stepCode, done.step.ifBlank { it }) ?: it, failure)
        }
        if (!done.finished) throw InstallFailed(applicationContext.getString(R.string.install_failed_generic))
        return done
    }

    protected fun failure(message: String?): Result =
        Result.failure(workDataOf(WorkKeys.ERROR to (message ?: applicationContext.getString(R.string.install_failed_generic))))

    /** Carries the structured cause of an install failure, when the installer gave one, next to the message. */
    protected fun failure(e: Throwable): Result {
        val detail = (e as? InstallFailed)?.failure?.let { workJson.encodeToString(InstallFailure.serializer(), it) }
        return Result.failure(workDataOf(WorkKeys.ERROR to (e.message ?: applicationContext.getString(R.string.install_failed_generic)), WorkKeys.FAILURE to detail))
    }

    class InstallFailed(message: String, val failure: InstallFailure? = null) : Exception(message)

    private companion object {
        const val TAG = "InstallWorker"
        const val PROGRESS_INTERVAL_MS = 300L
        const val FOREGROUND_RETRY_MS = 5_000L
    }
}

/** Downloads the game, libraries, assets and loader for one instance. */
@HiltWorker
class InstanceInstallWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    startup: Startup,
    changes: GameFilesChanges,
    gate: DownloadGate,
    private val installer: InstanceInstaller,
    private val instances: InstanceRepository,
    private val recheck: ModRecheck,
    private val edits: ContentEdits,
) : InstallWorkerBase(context, params, startup, changes, gate) {
    private val instanceId get() = inputData.getString(WorkKeys.INSTANCE_ID).orEmpty()
    private val target get() = inputData.getString(WorkKeys.TARGET)?.let { workJson.decodeFromString(VersionTarget.serializer(), it) }
    private val deleteOnFailure get() = inputData.getBoolean(WorkKeys.DELETE_ON_FAILURE, false)
    private var name: String? = null

    override val title: String get() = applicationContext.getString(R.string.notif_install_game, name ?: "")
    override val uniqueName: String get() = InstallWork.instanceName(instanceId)

    override suspend fun refused(): Result {
        name = runCatching { instances.get(instanceId)?.name }.getOrNull()
        if (deleteOnFailure) runCatching { instances.delete(instanceId) }
        return super.refused()
    }

    override suspend fun run(): Result {
        val instance = instances.get(instanceId) ?: return failure(applicationContext.getString(R.string.install_failed_gone))
        name = instance.name
        // Holds the instance lock, so a game started between enqueue and now stops the install, and Play waits for it.
        return try {
            edits.install(instanceId) { install(instance) }
        } catch (e: InstanceBusyException) {
            failure(applicationContext.getString(R.string.install_game_running))
        }
    }

    private suspend fun install(instance: Instance): Result {
        return try {
            val target = target
            follow(installer.install(target?.applyTo(instance) ?: instance))
            if (target != null) {
                instances.get(instance.id)?.let { changed ->
                    try {
                        recheck.run(changed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("InstallWorker", "Could not check the mods again", e)
                    }
                }
            }
            Result.success(workDataOf(WorkKeys.INSTANCE_ID to instance.id))
        } catch (e: CancellationException) {
            if (deleteOnFailure && cancelledByUser()) withContext(NonCancellable) { runCatching { instances.delete(instance.id) } }
            throw e
        } catch (e: Exception) {
            if (deleteOnFailure) runCatching { instances.delete(instance.id) }
            failure(e)
        }
    }
}

/** Installs a checked modpack as a new instance. */
@HiltWorker
class ModpackInstallWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    startup: Startup,
    changes: GameFilesChanges,
    gate: DownloadGate,
    private val importer: ModpackImporter,
    private val instances: InstanceRepository,
    private val scan: InstallScan,
    private val recheck: ModRecheck,
    private val edits: ContentEdits,
    private val defaultsApplier: NewInstanceDefaultsApplier? = null,
) : InstallWorkerBase(context, params, startup, changes, gate) {
    private var name: String? = null

    override val title: String get() = applicationContext.getString(R.string.notif_install_modpack, name ?: "")
    override val uniqueName: String get() = InstallWork.MODPACK_NAME

    private val dir: File? get() = inputData.getString(WorkKeys.WORK_DIR)?.let(::File)

    override suspend fun refused(): Result {
        dir?.let { dir ->
            name = runCatching { readJob(dir)?.plan?.name }.getOrNull()
            discardHalfMade(dir, instances)
            dir.deleteRecursively()
        }
        return super.refused()
    }

    override suspend fun run(): Result {
        val dir = dir ?: return failure(null)
        try {
            val job = readJob(dir) ?: return failure(applicationContext.getString(R.string.install_failed_gone))
            name = job.plan.name
            // A run stopped after its game finished installing only has the checks left; one killed earlier makes a new game.
            val finished = finishedGame(dir, instances)
            if (finished == null) discardHalfMade(dir, instances)
            var created: String? = finished
            var goneOnDownload = emptyList<String>()
            if (finished == null) follow(
                importer.install(job.plan, File(dir, InstallWork.PACK_FILE), job.skip, job.config, ::cancelledByUser)
                    .map { event ->
                        goneOnDownload = event.gone
                        event.instanceId?.takeIf { it != created }?.let { id ->
                            created = id
                            File(dir, InstallWork.CREATED_FILE).writeText(id)
                        }
                        event.progress
                    },
            )
            val gone = goneOnDownload
            val unavailable = job.plan.notAvailable
            // The checks download mods and turn some off, so they hold the instance lock and Play waits for them.
            val report = created?.let { id ->
                try {
                    edits.install(id) {
                        instances.get(id)?.let { inst ->
                            try {
                                defaultsApplier?.apply(inst)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("InstallWorker", "Could not apply new instance defaults", e)
                            }
                            try {
                                recheck.run(inst)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("InstallWorker", "Could not deep-scan installed modpack mods", e)
                            }
                            scan.run(inst, job.plan, job.skip)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("InstallWorker", "Could not check what the mods need", e)
                    null
                }
            }
            val wontStart = report?.wontStart.orEmpty()
            val newerBuilds = report?.newerBuilds.orEmpty()
            val offSteps = report?.off.orEmpty()
            dir.deleteRecursively()
            return Result.success(
                Data.Builder()
                    .putString(WorkKeys.INSTANCE_ID, created)
                    .putInt(WorkKeys.GONE_COUNT, gone.size)
                    // Work output is capped at 10 KB, so a long list is cut short.
                    .putStringArray(WorkKeys.GONE_NAMES, gone.take(MAX_GONE_NAMES).map { it.take(80) }.toTypedArray())
                    .putInt(WorkKeys.UNAVAILABLE_COUNT, unavailable.size)
                    .putStringArray(WorkKeys.UNAVAILABLE_NAMES, unavailable.take(MAX_GONE_NAMES).map { it.take(80) }.toTypedArray())
                    .putStringArray(WorkKeys.WONT_START, wontStart.take(MAX_GONE_NAMES).map { it.encode().take(160) }.toTypedArray())
                    .putStringArray(WorkKeys.NEWER_BUILDS, newerBuilds.take(MAX_GONE_NAMES).map { it.encode().take(200) }.toTypedArray())
                    .putInt(WorkKeys.OFF_COUNT, offSteps.size)
                    .putStringArray(WorkKeys.OFF_STEPS, offSteps.take(MAX_OFF_STEPS).map { it.encode().take(120) }.toTypedArray())
                    .build(),
            )
        } catch (e: CancellationException) {
            // Android may run a stopped worker again, so only a user cancel drops the pack.
            if (cancelledByUser()) {
                withContext(NonCancellable) {
                    discardHalfMade(dir, instances)
                    dir.deleteRecursively()
                }
            }
            throw e
        } catch (e: Exception) {
            discardHalfMade(dir, instances)
            // A network failure keeps the pack and its job, so Try again can pick up with the files already downloaded.
            if ((e as? InstallFailed)?.failure?.resumable == true) File(dir, InstallWork.RESUME_FILE).writeText("1") else dir.deleteRecursively()
            return failure(e)
        }
    }

    private fun readJob(dir: File): ModpackJob? =
        File(dir, InstallWork.JOB_FILE).takeIf { it.isFile }?.readText()
            ?.let { text -> runCatching { workJson.decodeFromString(ModpackJob.serializer(), text) }.getOrNull() }
}

/** Updates a managed modpack; the importer stages, swaps and restores, so a stop at any point leaves a working instance. */
@HiltWorker
class ModpackUpdateWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    startup: Startup,
    changes: GameFilesChanges,
    gate: DownloadGate,
    private val importer: DefaultModpackImporter,
    private val instances: InstanceRepository,
    private val edits: ContentEdits,
    private val devices: DeviceProfileStore,
    private val recheck: ModRecheck,
) : InstallWorkerBase(context, params, startup, changes, gate) {
    private val instanceId get() = inputData.getString(WorkKeys.INSTANCE_ID).orEmpty()
    private var name: String? = null

    override val title: String get() = applicationContext.getString(R.string.notif_install_modpack, name ?: "")
    override val uniqueName: String get() = InstallWork.updateName(instanceId)

    private val dir: File? get() = inputData.getString(WorkKeys.WORK_DIR)?.let(::File)

    override suspend fun refused(): Result {
        withContext(NonCancellable) { importer.recoverUpdate(instanceId) }
        dir?.deleteRecursively()
        return super.refused()
    }

    override suspend fun run(): Result {
        val dir = dir ?: return failure(null)
        name = runCatching { instances.get(instanceId)?.name }.getOrNull()
        // Holds the instance lock, so a game started between enqueue and now stops the update, and Play waits for it.
        return try {
            edits.install(instanceId) { update(dir) }
        } catch (e: InstanceBusyException) {
            dir.deleteRecursively()
            failure(applicationContext.getString(R.string.modpack_update_game_running))
        }
    }

    private suspend fun update(dir: File): Result {
        withContext(NonCancellable) { importer.recoverUpdate(instanceId) }
        return try {
            val versionId = inputData.getString(WorkKeys.VERSION_ID)
            val pack = File(dir, InstallWork.PACK_FILE)
            val device = runCatching { devices.load() }.getOrNull()
            var report = UpdateReport()
            follow(
                if (versionId != null) importer.update(instanceId, versionId, device) { report = it }
                else importer.updateFromFile(instanceId, pack, device) { report = it },
            )
            instances.get(instanceId)?.let { updated ->
                try {
                    recheck.run(updated)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("InstallWorker", "Could not deep-scan updated modpack mods", e)
                }
            }
            dir.deleteRecursively()
            Result.success(
                workDataOf(
                    WorkKeys.INSTANCE_ID to instanceId,
                    WorkKeys.TURNED_OFF to report.turnedOff.toTypedArray(),
                    WorkKeys.DELETED to report.deleted.toTypedArray(),
                ),
            )
        } catch (e: CancellationException) {
            if (cancelledByUser()) withContext(NonCancellable) { dir.deleteRecursively() }
            throw e
        } catch (e: Exception) {
            dir.deleteRecursively()
            failure(e)
        }
    }
}

internal suspend fun finishedGame(dir: File, instances: InstanceRepository): String? {
    val id = File(dir, InstallWork.CREATED_FILE).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return id.takeIf { instances.get(it)?.installed == true }
}

/** Deletes the game a modpack install in [dir] created, unless that game finished installing. */
internal suspend fun discardHalfMade(dir: File, instances: InstanceRepository) {
    val id = File(dir, InstallWork.CREATED_FILE).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() } ?: return
    runCatching {
        val instance = instances.get(id)
        if (instance != null && !instance.installed) instances.delete(id)
    }
    File(dir, InstallWork.CREATED_FILE).delete()
}
