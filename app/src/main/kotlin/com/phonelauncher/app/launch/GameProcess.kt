package com.phonelauncher.app.launch

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Whether the `:game` process is alive. It outlives a killed launcher process and the launch record kept there. */
fun interface GameProcessCheck {
    fun alive(): Boolean

    /** Kills the `:game` process and waits for it to go; true once none is alive. Blocks, so call it off the main thread. */
    fun kill(): Boolean = !alive()
}

class AndroidGameProcessCheck @Inject constructor(@param:ApplicationContext private val context: Context) : GameProcessCheck {
    /** A cached process has no game activity or service left; Android just hasn't reclaimed it yet. */
    override fun alive(): Boolean =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .any { it.processName == context.packageName + ":game" && it.importance < RunningAppProcessInfo.IMPORTANCE_CACHED }

    override fun kill(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java)
        val name = context.packageName + ":game"
        repeat(KILL_TRIES) {
            val running = am.runningAppProcesses.orEmpty().filter { it.processName == name }
            if (running.isEmpty()) return true
            running.forEach { Process.killProcess(it.pid) }
            Thread.sleep(KILL_POLL_MS)
        }
        return !alive()
    }

    private companion object {
        const val KILL_TRIES = 50
        const val KILL_POLL_MS = 100L
    }
}
