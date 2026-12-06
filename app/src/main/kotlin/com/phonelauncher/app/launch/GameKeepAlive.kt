package com.phonelauncher.app.launch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.phonelauncher.app.R
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** The instance name to show while a launch or a game is in progress, or null when none is. */
internal fun LaunchState.keepAliveName(): String? = when (this) {
    is LaunchState.Working -> when (step) {
        LaunchStep.WAITING_FOR_CHANGE,
        LaunchStep.CHECKING_ACCOUNT,
        LaunchStep.PICKING_SETTINGS -> null
        LaunchStep.STARTING,
        LaunchStep.WAITING_FOR_PICTURE,
        LaunchStep.UPDATING_MODS,
        LaunchStep.TURNING_OFF_MODS,
        LaunchStep.RAISING_MEMORY,
        LaunchStep.FIXING_CAUSE -> instanceName
    }
    is LaunchState.Playing -> instanceName
    is LaunchState.NoPicture -> instanceName
    is LaunchState.Hung -> instanceName
    else -> null
}

/**
 * Keeps this process out of the cached list while a game runs. The game is in its own process, so the launcher
 * has nothing on screen then, and on a phone short of memory lmkd killed it, taking the watchdogs and the
 * recorder with it.
 */
interface GameKeepAlive {
    fun start(instanceName: String)

    fun stop()
}

internal object KeepAliveCoordinator {
    enum class State { STOPPED, STARTING, RUNNING }

    private val lock = Any()
    private var state = State.STOPPED
    private var desiredName: String? = null
    private var activeService: KeepAliveService? = null

    fun start(name: String, startForegroundService: () -> Unit) {
        var serviceToUpdate: KeepAliveService? = null
        synchronized(lock) {
            desiredName = name
            when (state) {
                State.STOPPED -> {
                    state = State.STARTING
                    try {
                        startForegroundService()
                    } catch (e: RuntimeException) {
                        state = State.STOPPED
                        desiredName = null
                        throw e
                    }
                }
                State.STARTING -> Unit
                State.RUNNING -> serviceToUpdate = activeService
            }
        }
        serviceToUpdate?.updateNotification(name)
    }

    fun stop() {
        var serviceToStop: KeepAliveService? = null
        synchronized(lock) {
            desiredName = null
            when (state) {
                State.STOPPED -> return
                // Let onStartCommand call startForeground() first, then stopSelf(startId).
                State.STARTING -> return
                State.RUNNING -> {
                    serviceToStop = activeService
                    activeService = null
                    state = State.STOPPED
                }
            }
        }
        serviceToStop?.stopSelf()
    }

    fun initialName(intentName: String?): String = synchronized(lock) {
        desiredName ?: intentName.orEmpty()
    }

    fun onForegroundStarted(service: KeepAliveService, shownName: String): Boolean {
        var nameToUpdate: String? = null
        val keepRunning = synchronized(lock) {
            val current = desiredName
            if (current == null) {
                if (activeService === service || state == State.STARTING) {
                    activeService = null
                    state = State.STOPPED
                }
                false
            } else {
                state = State.RUNNING
                activeService = service
                if (current != shownName) nameToUpdate = current
                true
            }
        }
        if (keepRunning && nameToUpdate != null) {
            service.updateNotification(nameToUpdate!!)
        }
        return keepRunning
    }

    fun onForegroundFailed(service: KeepAliveService) {
        synchronized(lock) {
            if (activeService === service || state == State.STARTING) {
                activeService = null
                state = State.STOPPED
            }
        }
    }

    fun onDestroy(service: KeepAliveService) {
        synchronized(lock) {
            if (activeService === service) {
                activeService = null
                state = State.STOPPED
            }
        }
    }

    @VisibleForTesting
    fun resetForTest() {
        synchronized(lock) {
            state = State.STOPPED
            desiredName = null
            activeService = null
        }
    }
}

@Singleton
class ServiceGameKeepAlive @Inject constructor(@param:ApplicationContext private val context: Context) : GameKeepAlive {
    override fun start(instanceName: String) {
        try {
            KeepAliveCoordinator.start(instanceName) {
                ContextCompat.startForegroundService(context, Intent(context, KeepAliveService::class.java).putExtra(EXTRA_NAME, instanceName))
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not keep the launcher alive: ${e.message}")
        }
    }

    override fun stop() {
        KeepAliveCoordinator.stop()
    }

    internal companion object {
        const val TAG = "GameKeepAlive"
        const val EXTRA_NAME = "instanceName"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class GameKeepAliveModule {
    @Binds
    abstract fun gameKeepAlive(impl: ServiceGameKeepAlive): GameKeepAlive
}

/** Makes the launcher process a foreground service; its notification sits on a silent minimum-importance channel and the app never asks to show it. */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = KeepAliveCoordinator.initialName(intent?.getStringExtra(ServiceGameKeepAlive.EXTRA_NAME))
        val notification = buildNotification(name)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: RuntimeException) {
            Log.w(ServiceGameKeepAlive.TAG, "could not go foreground: ${e.message}")
            KeepAliveCoordinator.onForegroundFailed(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!KeepAliveCoordinator.onForegroundStarted(this, name)) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        KeepAliveCoordinator.onDestroy(this)
        super.onDestroy()
    }

    internal fun updateNotification(name: String) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(name), type)
        } catch (e: RuntimeException) {
            Log.w(ServiceGameKeepAlive.TAG, "could not update foreground notification: ${e.message}")
        }
    }

    private fun buildNotification(name: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(OLD_CHANNEL)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel_playing), NotificationManager.IMPORTANCE_MIN).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_download)
            .setContentTitle(getString(R.string.notif_playing, name))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private companion object {
        const val CHANNEL = "playing_min"
        const val OLD_CHANNEL = "playing"
        const val NOTIFICATION_ID = 7302
    }
}
