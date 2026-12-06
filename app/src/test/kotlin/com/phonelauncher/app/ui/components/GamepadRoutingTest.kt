package com.phonelauncher.app.ui.components

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How [GamepadKeys] routes controller keys between windows, the controller keyboard and the system's fallbacks. */
@RunWith(RobolectricTestRunner::class)
class GamepadRoutingTest {
    private val dispatched = mutableListOf<KeyEvent>()
    private var backs = 0
    private val sunk = mutableListOf<KeyEvent>()
    private val sink: (KeyEvent) -> Unit = { sunk += it }

    @Before
    fun setUp() {
        GamepadKeys.reset()
    }

    private fun key(action: Int, code: Int, device: Int = 3) = KeyEvent(0, 0, action, code, 0, 0, device, 0, 0, InputDevice.SOURCE_GAMEPAD)

    private fun route(action: Int, code: Int, window: Any? = null, main: Boolean = false, device: Int = 3): Boolean? =
        GamepadKeys.route(key(action, code, device), { dispatched += it; false }, { backs++ }, main, window)

    private fun press(code: Int, window: Any? = null, main: Boolean = false): List<Boolean?> =
        listOf(route(KeyEvent.ACTION_DOWN, code, window, main), route(KeyEvent.ACTION_UP, code, window, main))

    private fun triggers(device: Int, value: Float): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                setAxisValue(MotionEvent.AXIS_LTRIGGER, value)
                setAxisValue(MotionEvent.AXIS_BRAKE, value)
            },
        )
        return MotionEvent.obtain(0, 0, MotionEvent.ACTION_MOVE, 1, props, coords, 0, 0, 1f, 1f, device, 0, InputDevice.SOURCE_JOYSTICK, 0)
    }

    @Test
    fun bThatClosesTheKeyboardNeverGoesBack() {
        lateinit var self: (KeyEvent) -> Unit
        self = { if (it.action == KeyEvent.ACTION_DOWN) GamepadKeys.endCapture(self) }
        GamepadKeys.startCapture(null, self)
        assertEquals(listOf(true, true), press(KeyEvent.KEYCODE_BUTTON_B))
        assertNull(GamepadKeys.capture)
        assertEquals(0, backs)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, backs)
    }

    @Test
    fun aThatClosesTheKeyboardNeverClicksTheField() {
        lateinit var self: (KeyEvent) -> Unit
        self = { if (it.action == KeyEvent.ACTION_DOWN) GamepadKeys.endCapture(self) }
        GamepadKeys.startCapture(null, self)
        assertEquals(listOf(true, true), press(KeyEvent.KEYCODE_BUTTON_A))
        assertTrue("A's release must not become a click", dispatched.isEmpty())
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_CENTER), dispatched.map { it.keyCode })
    }

    @Test
    fun unusedButtonsAreConsumedSoNoFallbackRuns() {
        val unused = listOf(
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z, KeyEvent.KEYCODE_BUTTON_1, KeyEvent.KEYCODE_BUTTON_16,
        )
        for (code in unused) {
            dispatched.clear()
            assertEquals("${KeyEvent.keyCodeToString(code)} must be consumed", listOf(true, true), press(code))
            assertEquals("${KeyEvent.keyCodeToString(code)} still reaches the views", listOf(code, code), dispatched.map { it.keyCode })
        }
        assertEquals("Guide keeps the system's handling", listOf(null, null), press(KeyEvent.KEYCODE_BUTTON_MODE))
        assertEquals(0, backs)
    }

    @Test
    fun startRunsTheMainActionOnlyInTheMainWindow() {
        var runs = 0
        val unregister = StartShortcut.register { runs++ }
        press(KeyEvent.KEYCODE_BUTTON_START, main = false)
        assertEquals(0, runs)
        press(KeyEvent.KEYCODE_BUTTON_START, main = true)
        assertEquals(1, runs)
        unregister()
        dispatched.clear()
        assertEquals(listOf(true, true), press(KeyEvent.KEYCODE_BUTTON_START, main = true))
        assertEquals(2, dispatched.size)
    }

    @Test
    fun keyboardKeysAreLeftAlone() {
        val e = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_X, 0, 0, 7, 0, 0, InputDevice.SOURCE_KEYBOARD)
        assertNull(GamepadKeys.route(e, { true }, {}))
    }

    @Test
    fun shouldersSwitchOnlyTheTabsOfTheirWindow() {
        val page = Any()
        val sheet = Any()
        val pageShifts = mutableListOf<Int>()
        val sheetShifts = mutableListOf<Int>()
        val a = TabShortcuts.register(page) { pageShifts += it }
        val b = TabShortcuts.registerChoice(TabShortcuts.ChoiceShortcut({ false }, { sheetShifts += it }, sheet))
        try {
            press(KeyEvent.KEYCODE_BUTTON_R1, window = sheet)
            assertEquals(listOf(1), sheetShifts)
            assertTrue("the page behind the sheet must not switch tabs", pageShifts.isEmpty())
            press(KeyEvent.KEYCODE_BUTTON_L1, window = page)
            assertEquals(listOf(-1), pageShifts)
            assertEquals(listOf(1), sheetShifts)
            press(KeyEvent.KEYCODE_BUTTON_L1, window = Any())
            assertEquals(listOf(-1), pageShifts)
            assertEquals(listOf(1), sheetShifts)
        } finally {
            a()
            b()
        }
    }

    @Test
    fun keyboardOnlyTakesKeysFromItsOwnWindow() {
        val page = Any()
        val sheet = Any()
        GamepadKeys.startCapture(sheet, sink)
        assertEquals(listOf(true, true), press(KeyEvent.KEYCODE_BUTTON_X, window = page))
        assertTrue(sunk.isEmpty())
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_X), dispatched.map { it.keyCode })
        press(KeyEvent.KEYCODE_BUTTON_X, window = sheet)
        assertEquals(2, sunk.size)
        GamepadKeys.endCapture(sink)
    }

    @Test
    fun aPressStartedInTheKeyboardEndsThereAfterAWindowChange() {
        val page = Any()
        GamepadKeys.startCapture(page, sink)
        route(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, page)
        GamepadKeys.endCapture(sink)
        assertEquals(true, route(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, Any()))
        assertEquals(0, backs)
        GamepadKeys.focusLost()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, backs)
    }

    @Test
    fun aTriggerSentAsBothKeyAndAxisIsOnePress() {
        GamepadKeys.startCapture(null, sink)
        route(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_L2)
        GamepadKeys.motion(triggers(3, 1f))
        route(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_L2)
        GamepadKeys.motion(triggers(3, 0.4f))
        assertEquals("held between the thresholds", listOf(KeyEvent.ACTION_DOWN), sunk.map { it.action })
        GamepadKeys.motion(triggers(3, 0f))
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), sunk.map { it.action })
        assertTrue(sunk.all { it.keyCode == KeyEvent.KEYCODE_BUTTON_L2 })
        GamepadKeys.endCapture(sink)
    }

    @Test
    fun triggersOfTwoPadsAreTrackedApart() {
        GamepadKeys.startCapture(null, sink)
        GamepadKeys.motion(triggers(3, 1f))
        GamepadKeys.motion(triggers(4, 1f))
        GamepadKeys.motion(triggers(3, 0f))
        assertEquals(listOf(3, 4, 3), sunk.map { it.deviceId })
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), sunk.map { it.action })
        GamepadKeys.endCapture(sink)
    }

    @Test
    fun analogOnlyTriggerUsesHysteresis() {
        GamepadKeys.startCapture(null, sink)
        GamepadKeys.motion(triggers(3, 0.45f))
        assertTrue("below the press threshold", sunk.isEmpty())
        GamepadKeys.motion(triggers(3, 0.6f))
        GamepadKeys.motion(triggers(3, 0.35f))
        GamepadKeys.motion(triggers(3, 0.6f))
        assertEquals(1, sunk.size)
        GamepadKeys.motion(triggers(3, 0.2f))
        assertEquals(2, sunk.size)
        assertFalse(sunk.last().action == KeyEvent.ACTION_DOWN)
        GamepadKeys.endCapture(sink)
    }
}
