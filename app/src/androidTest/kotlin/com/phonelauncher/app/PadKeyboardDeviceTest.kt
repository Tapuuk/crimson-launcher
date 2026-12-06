package com.phonelauncher.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.GamepadKeys
import com.phonelauncher.app.ui.components.PAD_KEYBOARD_TAG
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.mapGamepadKeys
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** On a device, with real focus and a real system keyboard: a controller gets our keyboard, touch gets the system one. */
@RunWith(AndroidJUnit4::class)
class PadKeyboardDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var text by mutableStateOf("")

    @Before
    fun setUp() {
        compose.runOnUiThread {
            GamepadKeys.touched()
            compose.activity.window.mapGamepadKeys()
        }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        SecondaryButton("Above", {})
                        BrickField(text, { text = it }, label = "Name")
                        Text("Plain text")
                    }
                }
            }
        }
    }

    private fun pad(code: Int) {
        val t = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0, 5, 0, 0, InputDevice.SOURCE_GAMEPAD))
        instrumentation.sendKeySync(KeyEvent(t, t + 20, KeyEvent.ACTION_UP, code, 0, 0, 5, 0, 0, InputDevice.SOURCE_GAMEPAD))
        compose.waitForIdle()
    }

    private fun ours() = compose.onAllNodes(hasTestTag(PAD_KEYBOARD_TAG)).fetchSemanticsNodes().isNotEmpty()

    private fun systemKeyboardShown(): Boolean {
        Thread.sleep(800)
        var shown = false
        compose.runOnUiThread {
            shown = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    @Test
    fun controllerGetsOurKeyboard() {
        pad(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Above").assertIsFocused()
        pad(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(hasSetTextAction()).assertIsFocused()
        assertFalse("focus alone opened a keyboard", ours() || systemKeyboardShown())
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue("A did not open the controller keyboard", ours())
        assertFalse("the system keyboard opened as well", systemKeyboardShown())
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_DPAD_RIGHT)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_BUTTON_Y)
        assertEquals("qw ", text)
        pad(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals("qw", text)
        pad(KeyEvent.KEYCODE_BUTTON_B)
        assertFalse("B did not close it", ours())
        compose.onNode(hasSetTextAction()).assertIsFocused()
        pad(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Above").assertIsFocused()
        assertFalse(ours() || systemKeyboardShown())
    }

    @Test
    fun touchGetsTheSystemKeyboardAndATapOutsideHidesIt() {
        compose.onNode(hasSetTextAction()).performClick()
        assertTrue("tapping the field did not show the system keyboard", systemKeyboardShown())
        assertFalse(ours())
        compose.onNodeWithText("Plain text").performClick()
        assertFalse("a tap outside left the system keyboard up", systemKeyboardShown())
    }
}
