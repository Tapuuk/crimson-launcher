package com.phonelauncher.engine.controls

import android.app.Activity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HardwareKeyboardTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val controls = GameControls(activity, null, 1f, sink = FakeSink())

    private fun key(code: Int, device: Int = 5, flags: Int = 0) =
        KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, 0, device, 0, flags, InputDevice.SOURCE_KEYBOARD)

    @Test fun aPhysicalKeyboardHidesTheTouchControlsAndItsKeysGoOnToTheGame() {
        assertFalse(controls.onKey(key(KeyEvent.KEYCODE_W)))
        assertEquals(View.INVISIBLE, controls.view.visibility)
    }

    @Test fun theOnScreenKeyboardLeavesTheTouchControlsShown() {
        controls.onKey(key(KeyEvent.KEYCODE_W, KeyCharacterMap.VIRTUAL_KEYBOARD, KeyEvent.FLAG_SOFT_KEYBOARD))
        assertEquals(View.VISIBLE, controls.view.visibility)
    }

    @Test fun thePhonesOwnButtonsLeaveTheTouchControlsShown() {
        controls.onKey(key(KeyEvent.KEYCODE_VOLUME_UP, device = 2))
        assertEquals(View.VISIBLE, controls.view.visibility)
    }
}
