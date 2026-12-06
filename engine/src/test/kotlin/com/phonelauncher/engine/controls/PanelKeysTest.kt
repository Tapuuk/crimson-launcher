package com.phonelauncher.engine.controls

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PanelKeysTest {
    private fun pad(code: Int) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, 0, 7, 0, 0, InputDevice.SOURCE_GAMEPAD)

    @Test fun aClicksTheFocusedItem() {
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, GameControls.forPanel(pad(KeyEvent.KEYCODE_BUTTON_A))!!.keyCode)
    }

    @Test fun otherButtonsAreDroppedSoAndroidMakesNoBackOrClickOfThem() {
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_1, KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_MODE,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_THUMBR)) {
            assertNull(KeyEvent.keyCodeToString(code), GameControls.forPanel(pad(code)))
        }
    }

    @Test fun dPadAndKeyboardKeysReachThePanel() {
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, GameControls.forPanel(pad(KeyEvent.KEYCODE_DPAD_DOWN))!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_ESCAPE, GameControls.forPanel(pad(KeyEvent.KEYCODE_ESCAPE))!!.keyCode)
    }
}
