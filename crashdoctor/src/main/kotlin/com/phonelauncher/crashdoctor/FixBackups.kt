package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The `fix-backups/<instanceId>` folders where fixes keep files they replaced. */
@Singleton
class FixBackups @Inject constructor(
    private val paths: LauncherPaths,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    fun dir(instanceId: String): File {
        require(ID.matches(instanceId)) { "Unsafe instance id $instanceId" }
        return File(File(paths.root, DefaultFixApplier.BACKUPS), instanceId)
    }

    suspend fun deleteFor(instanceId: String) {
        val dir = dir(instanceId)
        withContext(io) { dir.deleteRecursively() }
    }

    private companion object {
        val ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

/**
 * Deletes an instance's fix backups with the instance. A backup that can't be deleted now is left for
 * [DefaultFixApplier.pruneBackups], which drops backups of instances that no longer exist.
 */
class BackupCleaningInstanceRepository(
    private val delegate: InstanceRepository,
    private val backups: FixBackups,
) : InstanceRepository by delegate {
    override suspend fun delete(id: String) {
        delegate.delete(id)
        try {
            backups.deleteFor(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}
