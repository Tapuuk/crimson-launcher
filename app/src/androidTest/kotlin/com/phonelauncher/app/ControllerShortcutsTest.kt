package com.phonelauncher.app

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.ui.components.BarControls
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.FocusScreen
import com.phonelauncher.app.ui.components.GroupedMenu
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageTabs
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.StartAction
import com.phonelauncher.app.ui.components.mapGamepadKeys
import com.phonelauncher.app.ui.logs.LogBody
import com.phonelauncher.app.ui.logs.LogLevel
import com.phonelauncher.app.ui.logs.LogLine
import com.phonelauncher.app.ui.logs.LogViewState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Start, the shoulders on choice buttons, menus, bar controls and the log, driven with a controller. */
@RunWith(AndroidJUnit4::class)
class ControllerShortcutsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun mapKeys() {
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys(main = true) }
    }

    private fun press(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    @Test
    fun startRunsTheMainActionOnlyWhileEnabled() {
        var plays by mutableIntStateOf(0)
        var enabled by mutableStateOf(true)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost { StartAction(enabled) { plays++ } }
            }
        }
        press(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(1, plays)
        enabled = false
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(1, plays)
    }

    @Test
    fun shouldersPickChoicesWithoutTabsAndTabsWin() {
        var choice by mutableStateOf("a")
        var tab by mutableStateOf(0)
        var tabs by mutableStateOf(false)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        if (tabs) PageTabs(listOf(Choice(0, "Mods"), Choice(1, "Worlds")), tab, { tab = it })
                        ConnectedChoice(listOf(Choice("a", "Low"), Choice("b", "Mid"), Choice("c", "High")), choice, { choice = it })
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals("b", choice)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals("c", choice)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals("b", choice)
        tabs = true
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(1, tab)
        assertEquals("b", choice)
    }

    @Test
    fun menuEntriesTakeFocusAndButtons() {
        var open by mutableStateOf(false)
        val picked = mutableListOf<String>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        SecondaryButton("Account", { open = true })
                        GroupedMenu(
                            expanded = open,
                            onDismissRequest = { open = false },
                            groups = listOf(
                                listOf(MenuEntry("Steve", trailing = { Text("Offline") }) { open = false; picked += "steve" }),
                                listOf(MenuEntry("Manage accounts") { open = false; picked += "manage" }),
                            ),
                        )
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Account").assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("Offline").assertExists()
        compose.onNodeWithText("Steve").assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(false, open)
        assertEquals(emptyList<String>(), picked)
        press(KeyEvent.KEYCODE_BUTTON_A)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf("manage"), picked)
    }

    @Test
    fun pageStartsInContentNotInBarControls() {
        var active by mutableStateOf(false)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active) {
                        Column {
                            BarControls { SecondaryButton("Cancel", {}) }
                            SecondaryButton("Content", {})
                        }
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        active = true
        compose.waitForIdle()
        compose.onNodeWithText("Content").assertIsFocused()
    }

    @Test
    fun dpadPagesTheLogAsOneFocusStop() {
        val lines = List(600) { LogLine("[12:00:00] [main/INFO]: line $it", LogLevel.INFO) }
        val view = LogViewState(searching = false, query = "", wrap = true, follow = false)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        SecondaryButton("Above", {})
                        LogBody(lines, view, live = false, onCopyLine = {}, modifier = Modifier.height(400.dp))
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Above").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(0, view.list.firstVisibleItemIndex)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val paged = view.list.firstVisibleItemIndex
        assertTrue("one press should page past the first screen, at $paged", paged >= 10)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertTrue("a second press pages again", view.list.firstVisibleItemIndex > paged)
        press(KeyEvent.KEYCODE_BUTTON_R2)
        assertTrue("R2 jumps to the end", !view.list.canScrollForward)
        press(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(0, view.list.firstVisibleItemIndex)
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Above").assertIsFocused()
    }
}
