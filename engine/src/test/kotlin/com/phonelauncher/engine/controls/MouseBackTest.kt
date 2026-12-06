package com.phonelauncher.engine.controls

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MouseBackTest {
    private fun back(source: Int) = KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, 3, 0, 0, source)

    @Test fun theMouseBackButtonIsNotThePhonesBack() {
        assertTrue(MouseBack.isMouseKey(back(InputDevice.SOURCE_MOUSE)))
        assertTrue(MouseBack.isMouseKey(back(InputDevice.SOURCE_MOUSE_RELATIVE)))
        assertFalse(MouseBack.isMouseKey(back(InputDevice.SOURCE_KEYBOARD)))
        assertFalse(MouseBack.isMouseKey(back(InputDevice.SOURCE_TOUCHSCREEN)))
    }

    @Test fun onlyABackRightAfterTheButtonCountsAsTheMouse() {
        assertFalse(MouseBack.justUsed(0L, 100L))
        assertTrue(MouseBack.justUsed(1_000L, 1_100L))
        assertFalse(MouseBack.justUsed(1_000L, 1_000L + MouseBack.WINDOW_MS + 1))
    }
}
