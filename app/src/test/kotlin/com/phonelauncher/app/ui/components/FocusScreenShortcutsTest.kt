package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A page animating away stops listening to Start, L1 and R1. */
@RunWith(RobolectricTestRunner::class)
class FocusScreenShortcutsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var active by mutableStateOf(true)
    private var tab by mutableStateOf(0)
    private var starts = 0

    @Before
    fun setUp() {
        GamepadKeys.reset()
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys(main = true) }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = active) {
                        Column {
                            StartAction(enabled = true) { starts++ }
                            PageTabs(listOf(Choice(0, "One"), Choice(1, "Two")), tab, { tab = it })
                        }
                    }
                }
            }
        }
    }

    private fun pad(code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val e = KeyEvent(0, 0, action, code, 0, 0, 3, 0, 0, InputDevice.SOURCE_GAMEPAD)
            compose.runOnUiThread { compose.activity.window.callback.dispatchKeyEvent(e) }
        }
        compose.waitForIdle()
    }

    @Test
    fun activeScreenTakesStartAndShoulders() {
        assertTrue(StartShortcut.armed)
        pad(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(1, starts)
        pad(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(1, tab)
    }

    @Test
    fun exitingScreenLetsGoOfStartAndShoulders() {
        active = false
        compose.waitForIdle()
        assertFalse(StartShortcut.armed)
        pad(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(0, starts)
        pad(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(0, tab)
        active = true
        compose.waitForIdle()
        pad(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(1, tab)
    }
}
