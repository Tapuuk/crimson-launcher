package com.phonelauncher.core.storage

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File

/** Turns the FPS overlay on in the settings file named by the intent, from its own process, as the launcher does for the game. */
class SettingsWriterService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val file = File(intent!!.getStringExtra(FILE)!!)
        runBlocking { SettingsRepositoryImpl({ file }, Dispatchers.IO).update { it.copy(fpsOverlay = true) } }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        const val FILE = "file"
    }
}
