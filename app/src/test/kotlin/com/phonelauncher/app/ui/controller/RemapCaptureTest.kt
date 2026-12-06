package com.phonelauncher.app.ui.controller

import android.view.KeyEvent
import com.phonelauncher.app.ui.controller.RemapCapture.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemapCaptureTest {
    private val a = KeyEvent.KEYCODE_BUTTON_A
    private val y = KeyEvent.KEYCODE_BUTTON_Y
    private val guide = KeyEvent.KEYCODE_BUTTON_MODE
    private val capture = RemapCapture(setOf(a, y), timeoutMs = 5_000)

    private fun down(code: Int, now: Long = 0, repeat: Int = 0, pad: Boolean = true) = capture.key(code, true, repeat, pad, now)
    private fun up(code: Int, now: Long = 0) = capture.key(code, false, 0, true, now)

    @Test
    fun idlePassesEverything() {
        assertEquals(Result.Pass, down(a))
        assertEquals(Result.Pass, up(a))
    }

    @Test
    fun picksThePressedButtonAndUsesUpItsRelease() {
        capture.start(0)
        assertEquals(Result.Picked(y), down(y, 100))
        assertFalse(capture.waiting)
        assertEquals(Result.Swallow, up(y, 150))
        assertEquals(Result.Pass, down(a, 200))
    }

    @Test
    fun keyboardKeysPassWhileWaiting() {
        capture.start(0)
        assertEquals(Result.Pass, down(a, 10, pad = false))
        assertTrue(capture.waiting)
    }

    @Test
    fun otherPadButtonsAreUsedUpAndKeepWaiting() {
        capture.start(0)
        assertEquals(Result.Swallow, down(guide, 10))
        assertEquals(Result.Swallow, up(guide, 20))
        assertTrue(capture.waiting)
        assertEquals(Result.Picked(a), down(a, 30))
    }

    @Test
    fun timesOut() {
        capture.start(1_000)
        assertFalse(capture.expire(5_999))
        assertTrue(capture.waiting)
        assertTrue(capture.expire(6_000))
        assertFalse(capture.waiting)
        assertEquals(Result.Pass, down(a, 6_001))
    }

    @Test
    fun aLatePressAfterTheTimeoutPasses() {
        capture.start(0)
        assertEquals(Result.Pass, down(a, 5_000))
        assertFalse(capture.waiting)
    }

    @Test
    fun cancelStopsWaiting() {
        capture.start(0)
        capture.cancel()
        assertEquals(Result.Pass, down(a, 10))
    }

    @Test
    fun aHeldButtonsRepeatsAreUsedUpUntilRelease() {
        capture.start(0)
        assertEquals(Result.Picked(a), down(a, 10))
        assertEquals(Result.Swallow, down(a, 50, repeat = 1))
        assertEquals(Result.Swallow, up(a, 60))
        assertEquals(Result.Pass, down(a, 70, repeat = 0))
    }

    @Test
    fun extraPadButtonsCanBePicked() {
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z, KeyEvent.KEYCODE_BUTTON_1, KeyEvent.KEYCODE_BUTTON_16)) {
            val c = RemapCapture(setOf(a))
            c.start(0)
            assertEquals(Result.Picked(code), c.key(code, true, 0, true, 10))
        }
    }

    @Test
    fun guideIsNeverPicked() {
        val c = RemapCapture(emptySet())
        c.start(0)
        assertEquals(Result.Swallow, c.key(guide, true, 0, true, 10))
        assertTrue(c.waiting)
        assertFalse(RemapCapture.isExtraButton(guide))
    }

    @Test
    fun nonButtonPadKeysAreUsedUpAndKeepWaiting() {
        capture.start(0)
        assertEquals(Result.Swallow, down(KeyEvent.KEYCODE_DPAD_UP, 10))
        assertEquals(Result.Swallow, up(KeyEvent.KEYCODE_DPAD_UP, 20))
        assertTrue(capture.waiting)
    }
}
