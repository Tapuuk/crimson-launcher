package com.phonelauncher.engine.game

import android.app.Activity
import android.view.KeyEvent
import android.view.View

/**
 * The controller keyboard shown over the game when the game takes text and a controller is the last input. :app binds
 * it with its keyboard brick; unbound, the system keyboard opens as with touch. Called on the main thread.
 */
fun interface PadTextKeyboard {
    /** The keyboard's content, typing into [output]. [onClose] asks the game window to close it. */
    fun open(activity: Activity, output: Output, onClose: () -> Unit): Handle

    /** Where the keyboard's typing goes: the game's own text field, through its char and key input. */
    interface Output {
        fun type(text: String)
        fun backspace()
        fun cursor(left: Boolean)
        fun enter()
    }

    interface Handle : AutoCloseable {
        val view: View

        /** A controller key, both halves of each press; the game gets none of them while the keyboard is open. */
        fun key(event: KeyEvent)
    }
}
