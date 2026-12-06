package com.phonelauncher.app.launch

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Brings the game's task back to the front; false when no live game task exists. */
fun interface GameFront {
    fun resume(): Boolean
}

/** Brings the game's own task, which stays alive in the background after Home, back to the front. */
class GameResumer @Inject constructor(@param:ApplicationContext private val context: Context) : GameFront {
    /** False when no game task runs; the system keeps it across the launcher process, so no launcher state is needed. */
    override fun resume(): Boolean {
        val task = context.getSystemService(ActivityManager::class.java).appTasks.firstOrNull { task ->
            val info = task.taskInfo ?: return@firstOrNull false
            val running = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isRunning else @Suppress("DEPRECATION") info.numActivities > 0
            isLiveGameTask(info.baseIntent?.component?.className, running)
        } ?: return false
        task.moveToFront()
        return true
    }

    companion object {
        const val GAME_ACTIVITY = "com.phonelauncher.engine.game.GameActivity"

        /** A game task whose process died stays in Recents; bringing it back flashes black and drops to Home. */
        fun isLiveGameTask(className: String?, running: Boolean): Boolean = className == GAME_ACTIVITY && running
    }
}
