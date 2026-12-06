package com.phonelauncher.app.ui.controller

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ControllerTriggerKeysTest {
    private val l2 = KeyEvent.KEYCODE_BUTTON_L2
    private val r2 = KeyEvent.KEYCODE_BUTTON_R2
    private val none = emptyList<Pair<Int, Boolean>>()

    @Test
    fun triggerAxesPressAndReleaseL2AndR2Once() {
        val live = PadLive()
        assertEquals(none, live.triggers(0.1f, 0f))
        assertEquals(listOf(l2 to true), live.triggers(0.9f, 0f))
        assertEquals(none, live.triggers(1f, 0.2f))
        assertEquals(listOf(l2 to false, r2 to true), live.triggers(0f, 0.8f))
        assertEquals(listOf(r2 to false), live.triggers(0f, 0f))
    }

    @Test
    fun triggersPickL2AndR2WhileWaitingToRemap() {
        val live = PadLive()
        val capture = RemapCapture(setOf(l2, r2))
        capture.start(0)
        val (code, down) = live.triggers(0f, 1f).single()
        assertEquals(RemapCapture.Result.Picked(r2), capture.key(code, down, 0, true, 10))
        val (upCode, upDown) = live.triggers(0f, 0f).single()
        assertEquals(RemapCapture.Result.Swallow, capture.key(upCode, upDown, 0, true, 20))
    }

    @Test
    fun triggersPressAboveHalfAndReleaseBelowAThird() {
        val live = PadLive()
        assertEquals(none, live.triggers(0.45f, 0f))
        assertEquals(listOf(l2 to true), live.triggers(0.55f, 0f))
        assertEquals(none, live.triggers(0.4f, 0f))
        assertEquals(none, live.triggers(0.31f, 0f))
        assertEquals(none, live.triggers(0.6f, 0f))
        assertEquals(listOf(l2 to false), live.triggers(0.25f, 0f))
        assertEquals(none, live.triggers(0.45f, 0f))
    }

    @Test
    fun aTriggerKeyAndItsAxisCountAsOnePress() {
        val live = PadLive()
        assertEquals(true, live.button(1, l2, PadLive.KEY, true))
        assertEquals(none, live.triggers(1f, 0f, device = 1))
        assertEquals(listOf(l2), live.pressed)
        assertNull(live.button(1, l2, PadLive.KEY, false))
        assertEquals(listOf(l2), live.pressed)
        assertEquals(listOf(l2 to false), live.triggers(0f, 0f, device = 1))
        assertEquals(emptyList<Int>(), live.pressed)
    }

    @Test
    fun eachControllerHasItsOwnTriggers() {
        val live = PadLive()
        assertEquals(listOf(l2 to true), live.triggers(1f, 0f, device = 1))
        assertEquals(listOf(l2 to true), live.triggers(1f, 0f, device = 2))
        assertEquals(listOf(l2 to false), live.triggers(0f, 0f, device = 1))
        assertEquals(listOf(l2), live.pressed)
        assertEquals(listOf(l2 to false), live.triggers(0f, 0f, device = 2))
        assertEquals(emptyList<Int>(), live.pressed)
    }
}
