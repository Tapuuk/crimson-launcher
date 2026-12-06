package com.phonelauncher.app.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Clears what an install leaves behind once no install is waiting or running. When the process is
 * killed mid-install, Android brings WorkManager's foreground service back with the old progress
 * notification, and nothing removes it after the rerun ends.
 */
@Singleton
class InstallCleanup @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val work: InstallWork,
    private val instances: InstanceRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val wm get() = WorkManager.getInstance(context)
    private val installs = WorkQuery.fromTags(InstallWork.TAG_INSTANCE, InstallWork.TAG_MODPACK)

    /** Clears up each time the last install ends, for as long as the caller keeps collecting. */
    suspend fun watch() {
        wm.getWorkInfosFlow(installs).map(::idle).distinctUntilChanged().collect { if (it) clear() }
    }

    suspend fun clearIfIdle() {
        if (idle(wm.getWorkInfosFlow(installs).first())) clear()
    }

    private fun idle(infos: List<WorkInfo>) = infos.all { it.state.isFinished }

    private suspend fun clear() = withContext(io) {
        // Its class is internal to WorkManager, so it is named rather than referenced.
        val service = Intent().setClassName(context, FOREGROUND_SERVICE)
        try {
            context.stopService(service)
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop the install service", e)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications
            .filter { it.notification.channelId == InstallNotifications.CHANNEL && it.notification.flags and Notification.FLAG_ONGOING_EVENT != 0 }
            .forEach { manager.cancel(it.tag, it.id) }
        work.modpackRoot.listFiles()?.forEach { discardHalfMade(it, instances) }
        work.cleanUpModpack(keepResumable = true)
    }

    private companion object {
        const val TAG = "InstallCleanup"
        const val FOREGROUND_SERVICE = "androidx.work.impl.foreground.SystemForegroundService"
    }
}
