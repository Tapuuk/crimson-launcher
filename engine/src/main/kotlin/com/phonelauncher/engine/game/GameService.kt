package com.phonelauncher.engine.game

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process

/**
 * Lives in the `:game` process. The launcher binds it to learn the game process's pid and to get a
 * binder death notice when that process ends; the game Activity starts it in the foreground so Android
 * treats the running game as user-visible work.
 */
class GameService : Service() {
    private val binder = PidBinder()

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_FOREGROUND) goForeground()
        return START_NOT_STICKY
    }

    /** Swiping the game away in Recents stops it; otherwise this service would keep the game running with no window. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component?.className == GameActivity::class.java.name) GameActivity.stopRunningGame("recents")
        super.onTaskRemoved(rootIntent)
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_CHANNEL_ID)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Game running", NotificationManager.IMPORTANCE_MIN).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Minecraft is running")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Answers [TX_PID] with this process's pid and takes the access token for a launch with [TX_TOKEN], so the
     * token never travels in an Intent, which Android keeps with the activity record. Same-app callers only.
     */
    class PidBinder : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == TX_PID || code == TX_TOKEN) {
                if (getCallingUid() != Process.myUid()) return false
            }
            when (code) {
                TX_PID -> reply?.writeInt(Process.myPid())
                TX_TOKEN -> {
                    val channel = data.readString()
                    val token = data.readString()
                    if (channel != null && token != null) PendingTokens.put(channel, token)
                    reply?.writeInt(1)
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }
    }

    /** Tokens handed over by the launcher, keyed by launch channel; each is taken once. */
    object PendingTokens {
        private val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()
        fun put(channelDir: String, token: String) { tokens[channelDir] = token }
        fun take(channelDir: String): String? = tokens.remove(channelDir)
    }

    companion object {
        const val ACTION_FOREGROUND = "com.phonelauncher.engine.GAME_FOREGROUND"
        const val TX_PID = IBinder.FIRST_CALL_TRANSACTION
        const val TX_TOKEN = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val CHANNEL_ID = "game_min"
        private const val OLD_CHANNEL_ID = "game"
        private const val NOTIFICATION_ID = 7301

        fun sendToken(binder: IBinder, channelDir: String, token: String) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeString(channelDir)
                data.writeString(token)
                check(binder.transact(TX_TOKEN, data, reply, 0) && reply.readInt() == 1) { "The game process did not take the token" }
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun pidOf(binder: IBinder): Int {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                binder.transact(TX_PID, data, reply, 0)
                reply.readInt()
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}

/**
 * Runs a loader installer JVM in the `:installer` process, so it never shares a process with the game JVM.
 * Binding with [EXTRA_CHANNEL_DIR] starts it; the process exits when the installer does.
 */
class InstallerService : Service() {
    @Volatile private var started = false

    override fun onBind(intent: Intent): IBinder {
        val channel = intent.getStringExtra(EXTRA_CHANNEL_DIR)
        if (channel != null && !started) {
            started = true
            GameClipboard.init(this)
            Thread({ InstallerRunner.run(application, java.io.File(channel)) }, "Installer JVM").start()
        }
        return GameService.PidBinder()
    }

    companion object {
        const val EXTRA_CHANNEL_DIR = "com.phonelauncher.engine.INSTALLER_CHANNEL_DIR"
    }
}
