package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import com.phonelauncher.app.ui.instance.servers.ServerActions
import com.phonelauncher.app.ui.instance.servers.ServersScreen
import com.phonelauncher.app.ui.instance.servers.ServersUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.content.worlds.ServerEntry
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Moving around pages, dialogs, fields and pagers with a controller or a keyboard. */
@RunWith(RobolectricTestRunner::class)
class ControllerNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        GamepadKeys.reset()
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys(main = true) }
    }

    private fun pad(code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val e = KeyEvent(0, 0, action, code, 0, 0, 3, 0, 0, InputDevice.SOURCE_GAMEPAD)
            compose.runOnUiThread { compose.activity.window.callback.dispatchKeyEvent(e) }
        }
        compose.waitForIdle()
    }

    private fun focus(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText(text).assertIsFocused()
    }

    @Test
    fun dialogLeavesThePageFocusAlone() {
        var dialog by mutableStateOf(false)
        var page: FocusScreenState? = null
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = true) {
                        page = LocalFocusScreen.current
                        Column {
                            SecondaryButton("Top", {})
                            SecondaryButton("Tile", { dialog = true })
                        }
                        if (dialog) {
                            BrickDialog(
                                onDismissRequest = { dialog = false },
                                title = "Rename",
                                text = { BrickField("name", {}) },
                                confirmButton = { DialogButton("Save", { dialog = false }) },
                                dismissButton = { DialogButton("Cancel", { dialog = false }) },
                            )
                        }
                    }
                }
            }
        }
        pad(KeyEvent.KEYCODE_BUTTON_SELECT)
        focus("Tile")
        val state = page!!
        val tile = state.last
        dialog = true
        compose.waitForIdle()
        focus("Save")
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        assertSame(tile, state.last)
        assertEquals(2, state.nodes.size)
    }

    @Test
    fun removedControlLeavesFocusOnAnother() {
        var showMiddle by mutableStateOf(true)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = true) {
                        Column {
                            SecondaryButton("One", {})
                            if (showMiddle) SecondaryButton("Two", {})
                            SecondaryButton("Three", {})
                        }
                    }
                }
            }
        }
        pad(KeyEvent.KEYCODE_BUTTON_SELECT)
        focus("Two")
        showMiddle = false
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(isFocused()).fetchSemanticsNodes().size)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun tabLeavesAMultiLineField() {
        var text by mutableStateOf("")
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    Column {
                        BrickField(text, { text = it }, label = "Notes", singleLine = false)
                        SecondaryButton("After", {})
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        compose.onNodeWithText("After").assertIsFocused()
        assertFalse(text.contains('\t'))
    }

    @Test
    fun pagerTurnsWithArrowsAndShoulders() {
        lateinit var pager: PagerState
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                FocusRingHost {
                    FocusScreen(active = true) {
                        pager = rememberPagerState { 3 }
                        Box(Modifier.fillMaxSize()) {
                            HorizontalPager(pager, Modifier.fillMaxSize().testTag("pager").pagerKeys(pager)) { Text("Page $it") }
                            InlineIcon(Icons.Filled.Delete, "Delete", {})
                        }
                    }
                }
            }
        }
        pad(KeyEvent.KEYCODE_BUTTON_SELECT)
        compose.onNodeWithTag("pager").performSemanticsAction(SemanticsActions.RequestFocus)
        pad(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(1, pager.currentPage)
        pad(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(2, pager.currentPage)
        pad(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(1, pager.currentPage)
        compose.onNodeWithContentDescription("Delete").performSemanticsAction(SemanticsActions.RequestFocus)
        pad(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals(0, pager.currentPage)
        compose.onNodeWithContentDescription("Delete").assertIsFocused()
    }

    @Test
    fun serversDeleteFromTheSelectionBarKeepsFocus() {
        var servers by mutableStateOf(listOf(ServerEntry("Hypixel", "mc.hypixel.net"), ServerEntry("Friends", "192.168.1.20:25565")))
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                FocusRingHost {
                    FocusScreen(active = true) {
                        ServersScreen(
                            state = ServersUiState(loading = false, instanceName = "Fabric", servers = servers),
                            snackbar = SnackbarHostState(),
                            onBack = {},
                            actions = ServerActions({}, {}, { _, _, _ -> }, { _, _, _, _ -> }, { gone -> servers = servers.filterIndexed { i, _ -> i !in gone } }, { _, _ -> }),
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Hypixel").performTouchInput { longClick() }
        compose.waitForIdle()
        pad(KeyEvent.KEYCODE_BUTTON_SELECT)
        compose.onNodeWithContentDescription("Delete").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithContentDescription("Delete").assertIsFocused()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitForIdle()
        assertEquals(1, servers.size)
        assertEquals(1, compose.onAllNodes(isFocused()).fetchSemanticsNodes().size)
    }

    @Test
    fun serversMoveFromTheSelectionBar() {
        val servers = listOf(ServerEntry("Hypixel", "mc.hypixel.net"), ServerEntry("Friends", "192.168.1.20:25565"))
        val moves = mutableListOf<Pair<Int, Int>>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ServersScreen(
                    state = ServersUiState(loading = false, instanceName = "Fabric", servers = servers),
                    snackbar = SnackbarHostState(),
                    onBack = {},
                    actions = ServerActions({}, {}, { _, _, _ -> }, { _, _, _, _ -> }, {}, { from, to -> moves += from to to }),
                )
            }
        }
        compose.onNodeWithText("Hypixel").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Move down").performClick()
        assertEquals(listOf(0 to 1), moves)
    }
}
