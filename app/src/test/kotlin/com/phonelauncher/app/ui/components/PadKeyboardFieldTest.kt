package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

/** A text field with a controller: our keyboard instead of the system one, its shortcuts, and how it closes. */
@RunWith(RobolectricTestRunner::class)
class PadKeyboardFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var text by mutableStateOf("")
    private var done = 0
    private var backs = 0

    @Before
    fun setUp() {
        GamepadKeys.reset()
        compose.runOnUiThread { compose.activity.window.mapGamepadKeys() }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                BackHandler { backs++ }
                FocusRingHost {
                    Column {
                        SecondaryButton("Above", {})
                        BrickField(text, { text = it }, label = "Name", keyboardActions = KeyboardActions(onDone = { done++ }))
                        SecondaryButton("Below", {})
                        Text("Plain text")
                    }
                }
            }
        }
    }

    private fun pad(code: Int, repeat: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val e = KeyEvent(0, 0, action, code, repeat, 0, 3, 0, 0, InputDevice.SOURCE_GAMEPAD)
            compose.runOnUiThread { compose.activity.window.callback.dispatchKeyEvent(e) }
        }
        compose.waitForIdle()
    }

    private fun keyboardShown() = compose.onAllNodesWithTagCount(PAD_KEYBOARD_TAG) > 0

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    /** The view the system keyboard would attach to; it takes one only while the field has a platform input session. */
    private fun systemKeyboardCanAttach(): Boolean {
        var found = false
        compose.runOnUiThread {
            fun visit(v: View) {
                if (v.onCheckIsTextEditor() && v.onCreateInputConnection(EditorInfo()) != null) found = true
                if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
            visit(compose.activity.window.decorView)
        }
        return found
    }

    /** A controller press, then focus lands on the field as the D-pad would put it there. */
    private fun focusFieldWithController() {
        pad(KeyEvent.KEYCODE_BUTTON_SELECT)
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun focusAloneOpensNoKeyboard() {
        focusFieldWithController()
        assertFalse(keyboardShown())
        assertFalse("the system keyboard must not attach with a controller", systemKeyboardCanAttach())
    }

    @Test
    fun aOpensOurKeyboardAndItTypes() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
        assertFalse(systemKeyboardCanAttach())
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_DPAD_RIGHT)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals("qw", text)
        pad(KeyEvent.KEYCODE_BUTTON_Y)
        pad(KeyEvent.KEYCODE_BUTTON_THUMBL)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals("qw W", text)
        pad(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals("qw ", text)
        pad(KeyEvent.KEYCODE_BUTTON_L1)
        pad(KeyEvent.KEYCODE_BUTTON_L1)
        pad(KeyEvent.KEYCODE_BUTTON_L2)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals("q@w ", text)
        pad(KeyEvent.KEYCODE_BUTTON_R1)
        pad(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals("q@ ", text)
        compose.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun bClosesItAndFocusMovesOnAgain() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
        pad(KeyEvent.KEYCODE_BUTTON_B)
        assertFalse(keyboardShown())
        compose.onNode(hasSetTextAction()).assertIsFocused()
        pad(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Below").assertIsFocused()
        assertFalse(keyboardShown())
    }

    @Test
    fun menuIsDone() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_BUTTON_START)
        assertFalse(keyboardShown())
        assertEquals("q", text)
        assertEquals(1, done)
    }

    @Test
    fun touchClosesOurKeyboardAndBringsBackTheSystemOne() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
        compose.onNode(hasSetTextAction()).performClick()
        assertFalse(keyboardShown())
        assertTrue("touch should give the field to the system keyboard", systemKeyboardCanAttach())
    }

    @Test
    fun touchOutsideLetsGoOfTheField() {
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        assertTrue(systemKeyboardCanAttach())
        compose.onNodeWithText("Plain text").performClick()
        assertFalse(systemKeyboardCanAttach())
        assertFalse(keyboardShown())
    }

    @Test
    fun keyboardBrickShowsTheGrid() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(PAD_KEYBOARD_TAG).assertExists()
        compose.onNodeWithText("q").assertExists()
        compose.onNodeWithText("&123").assertExists()
        pad(KeyEvent.KEYCODE_BUTTON_L2)
        compose.onNodeWithText("abc").assertExists()
        compose.onNodeWithText("#").assertExists()
    }

    @Test
    fun bClosesTheKeyboardWithoutGoingBack() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
        pad(KeyEvent.KEYCODE_BUTTON_B)
        assertFalse(keyboardShown())
        assertEquals("B's release must not reach Back once the keyboard closed", 0, backs)
        pad(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, backs)
    }

    @Test
    fun aOnEnterClosesTheKeyboardWithoutOpeningItAgain() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        pad(KeyEvent.KEYCODE_DPAD_LEFT)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertFalse("A's release must not open the keyboard again", keyboardShown())
        assertEquals("q", text)
        assertEquals(1, done)
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
    }

    @Test
    fun keysForAnotherWindowDoNotReachTheKeyboard() {
        focusFieldWithController()
        pad(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(keyboardShown())
        val other = Any()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val e = KeyEvent(0, 0, action, KeyEvent.KEYCODE_BUTTON_A, 0, 0, 3, 0, 0, InputDevice.SOURCE_GAMEPAD)
            compose.runOnUiThread { GamepadKeys.route(e, { true }, {}, window = other) }
        }
        compose.waitForIdle()
        assertEquals("", text)
        assertTrue(keyboardShown())
    }
}
