package com.phonelauncher.engine.game

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class GameActivityBarsTest {
    @Suppress("DEPRECATION")
    @Test fun comingBackFromAnotherAppHidesTheSystemBarsAgain() {
        val activity = Robolectric.buildActivity(GameActivity::class.java).create().get()
        val decor = activity.window.decorView
        val hidden = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        // What Android 8 leaves after a share target or picker covered the game: the bars are back.
        decor.systemUiVisibility = decor.systemUiVisibility and hidden.inv()
        activity.onWindowFocusChanged(true)
        assertEquals(hidden, decor.systemUiVisibility and hidden)
    }
}
