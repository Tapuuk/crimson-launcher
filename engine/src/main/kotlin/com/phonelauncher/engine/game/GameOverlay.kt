package com.phonelauncher.engine.game

import android.view.ViewGroup
import com.phonelauncher.core.model.LiveFrameStats
import kotlinx.coroutines.flow.Flow

/**
 * Draws something over the running game, such as the FPS overlay. GameActivity attaches it to its control layer
 * on the main thread, with the game's live frame stats, and closes it when the Activity ends.
 * :app binds it; unbound, nothing is drawn.
 */
fun interface GameOverlay {
    fun attach(parent: ViewGroup, live: Flow<LiveFrameStats>): Handle

    /** The attached overlay: closing removes it; [shown] is the performance monitor's saved setting. */
    interface Handle : AutoCloseable {
        val shown: Boolean
        fun setShown(on: Boolean)
    }

    companion object {
        /** The tag on the overlay's view, so the controls editor can move it like a control. */
        const val VIEW_TAG = "pl-game-overlay"
    }
}
