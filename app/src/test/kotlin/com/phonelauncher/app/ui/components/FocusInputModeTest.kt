package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
class FocusInputModeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        GamepadKeys.reset()
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys(main = true) }
    }

    private fun sendKey(code: Int, source: Int = InputDevice.SOURCE_KEYBOARD, flags: Int = 0, deviceId: Int = 3) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(0, 0, action, code, 0, 0, deviceId, 0, flags, source)
            compose.runOnUiThread { compose.activity.window.callback.dispatchKeyEvent(event) }
        }
        compose.waitForIdle()
    }

    @Test
    fun keyboardModeAtLaunchWithoutKeyNavigationDoesNotFocusFieldOrButton() {
        lateinit var inputModeManager: InputModeManager
        compose.setContent {
            inputModeManager = LocalInputModeManager.current
            inputModeManager.requestInputMode(InputMode.Keyboard)
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = true) {
                        Column {
                            BrickField("", {}, label = "Notes")
                            SecondaryButton("Save", {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertFalse(GamepadKeys.navActive)
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        compose.onNodeWithText("Save").assertIsNotFocused()
    }

    @Test
    fun keyNavigationEnablesAutoFocusAndTouchClearsIt() {
        var active by mutableStateOf(false)
        compose.setContent {
            val inputModeManager = LocalInputModeManager.current
            inputModeManager.requestInputMode(InputMode.Keyboard)
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = active) {
                        Column {
                            BarControls { SecondaryButton("Back", {}) }
                            SecondaryButton("Action", {})
                        }
                    }
                }
            }
        }
        sendKey(KeyEvent.KEYCODE_DPAD_DOWN, deviceId = -1)
        assertTrue(GamepadKeys.navActive)
        active = true
        compose.waitForIdle()
        compose.onNodeWithText("Action").assertIsFocused()

        compose.runOnUiThread { GamepadKeys.touched() }
        assertFalse(GamepadKeys.navActive)
    }

    @Test
    fun systemKeysAndSoftKeyboardDoNotEnableNavActive() {
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost { SecondaryButton("Action", {}) }
            }
        }
        sendKey(KeyEvent.KEYCODE_BACK)
        assertFalse(GamepadKeys.navActive)
        sendKey(KeyEvent.KEYCODE_VOLUME_UP)
        assertFalse(GamepadKeys.navActive)
        sendKey(KeyEvent.KEYCODE_A, flags = KeyEvent.FLAG_SOFT_KEYBOARD)
        assertFalse(GamepadKeys.navActive)
    }
}
