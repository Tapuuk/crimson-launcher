package com.phonelauncher.app.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import com.phonelauncher.app.R
import com.phonelauncher.core.model.InstallProgress
import java.util.UUID

/** The silent, minimum-importance notification that Android requires for a foreground worker; the app never asks to show it. */
object InstallNotifications {
    const val CHANNEL = "installs_min"
    private const val OLD_CHANNEL = "installs"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(OLD_CHANNEL)
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.notif_channel_installs), NotificationManager.IMPORTANCE_MIN).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun foregroundInfo(context: Context, workId: UUID, title: String, progress: InstallProgress?): ForegroundInfo {
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_download)
            .setContentTitle(title)
            .setContentText(progress?.step ?: context.getString(R.string.notif_install_starting))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        val fraction = progress?.fraction()
        if (fraction == null) builder.setProgress(0, 0, true) else builder.setProgress(1000, (fraction * 1000).toInt(), false)
        val notification = builder.build()
        val notificationId = workId.hashCode()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }
}

fun InstallProgress.fraction(): Float? {
    val total = totalBytes?.takeIf { it > 0 }
    if (total != null) return (doneBytes.toFloat() / total).coerceIn(0f, 1f)
    val files = totalFiles?.takeIf { it > 0 } ?: return null
    return (doneFiles.toFloat() / files).coerceIn(0f, 1f)
}

/** Lets the install notification change only when its text or whole percent does, and at most twice a second. */
internal class NotificationThrottle(private val minIntervalMs: Long = 500L) {
    private var lastKey: Any? = null
    private var lastAt = 0L
    private var posted = false

    fun shouldPost(p: InstallProgress, nowMs: Long): Boolean {
        val key = Triple(p.step, p.fraction()?.let { (it * 100).toInt() }, p.finished)
        if (posted && key == lastKey) return false
        if (posted && !p.finished && nowMs - lastAt < minIntervalMs) return false
        lastKey = key
        lastAt = nowMs
        posted = true
        return true
    }
}
