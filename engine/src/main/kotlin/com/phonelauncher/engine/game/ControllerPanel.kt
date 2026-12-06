package com.phonelauncher.engine.game

import android.app.Activity
import android.view.View
import java.io.File

/**
 * The controller settings panel shown over the running game. :app binds it with its Controller screen; unbound, the
 * in-game menu has no Controller row and the Guide button goes to the game. Called on the main thread.
 */
fun interface ControllerPanel {
    /** The panel's content for [instanceId], whose game folder is [gameDir]. [onClose] asks the game window to close it. */
    fun open(activity: Activity, instanceId: String, gameDir: File, onClose: () -> Unit): Handle

    interface Handle : AutoCloseable {
        val view: View

        /** Goes back one step inside the panel; false when it is at its top level, so the caller closes it. */
        fun back(): Boolean
    }
}
