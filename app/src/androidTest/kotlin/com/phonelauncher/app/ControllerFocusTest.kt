package com.phonelauncher.app

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.PageTabs
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.mapGamepadKeys
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The launcher's pages driven with a controller: D-pad focus, A, B, L1 and R1, and no focus traps. */
@RunWith(AndroidJUnit4::class)
class ControllerFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun mapKeys() {
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys() }
    }

    private fun press(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    @Test
    fun dpadMovesFocusAndButtonsAct() {
        val clicks = mutableListOf<String>()
        var backs by mutableIntStateOf(0)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    BackHandler { backs++ }
                    Column {
                        SecondaryButton("One", { clicks += "one" })
                        SecondaryButton("Two", { clicks += "two" })
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("One").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Two").assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf("two"), clicks)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, backs)
    }

    @Test
    fun shouldersSwitchTabs() {
        var tab by mutableStateOf(0)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    PageTabs(listOf(Choice(0, "Mods"), Choice(1, "Worlds"), Choice(2, "Logs")), tab, { tab = it })
                }
            }
        }
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(1, tab)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(2, tab)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals(1, tab)
        compose.onNodeWithText("Worlds").assertIsSelected()
    }

    @Test
    fun sliderAndFieldLetFocusLeave() {
        var value by mutableStateOf(0.5f)
        var text by mutableStateOf("")
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        SecondaryButton("Above", {})
                        LauncherSlider(value, { value = it }, {}, 0f..1f, "Volume", "50%")
                        BrickField(text, { text = it }, label = "Name")
                        SecondaryButton("Below", {})
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Above").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("right on the slider should still move it, got $value", value > 0.5f)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(hasSetTextAction()).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Below").assertIsFocused()
    }

    @Test
    fun bClosesDialogFirst() {
        var open by mutableStateOf(true)
        var backs by mutableIntStateOf(0)
        var confirmed = false
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    BackHandler { backs++ }
                    if (open) {
                        BrickDialog(
                            onDismissRequest = { open = false },
                            title = "Delete world?",
                            confirmButton = { DialogButton("Delete", { confirmed = true; open = false }, destructive = true) },
                            dismissButton = { DialogButton("Cancel", { open = false }) },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Cancel").assertExists()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(false, open)
        assertEquals(0, backs)
        assertEquals(false, confirmed)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, backs)
    }
}
