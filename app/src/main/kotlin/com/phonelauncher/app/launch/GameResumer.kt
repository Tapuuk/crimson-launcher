package com.phonelauncher.app.launch

import android.app.ActivityManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Brings the game's own task, which stays alive in the background after Home, back to the front. */
class GameResumer @Inject constructor(@param:ApplicationContext private val context: Context) {
    /** False when no game task exists; the system keeps it across the launcher process, so no launcher state is needed. */
    fun resume(): Boolean {
        val task = context.getSystemService(ActivityManager::class.java).appTasks
            .firstOrNull { it.taskInfo?.baseIntent?.component?.className == GAME_ACTIVITY } ?: return false
        task.moveToFront()
        return true
    }

    private companion object {
        const val GAME_ACTIVITY = "com.phonelauncher.engine.game.GameActivity"
    }
}
