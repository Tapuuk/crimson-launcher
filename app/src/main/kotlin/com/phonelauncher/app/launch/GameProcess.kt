package com.phonelauncher.app.launch

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Whether the `:game` process is alive. It outlives a killed launcher process and the launch record kept there. */
fun interface GameProcessCheck {
    fun alive(): Boolean
}

class AndroidGameProcessCheck @Inject constructor(@param:ApplicationContext private val context: Context) : GameProcessCheck {
    /** A cached process has no game activity or service left; Android just hasn't reclaimed it yet. */
    override fun alive(): Boolean =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .any { it.processName == context.packageName + ":game" && it.importance < RunningAppProcessInfo.IMPORTANCE_CACHED }
}
