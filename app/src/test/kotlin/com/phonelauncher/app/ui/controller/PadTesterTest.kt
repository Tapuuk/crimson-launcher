package com.phonelauncher.app.ui.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class PadTesterTest {
    private val up = KeyEvent.KEYCODE_DPAD_UP
    private val down = KeyEvent.KEYCODE_DPAD_DOWN
    private val left = KeyEvent.KEYCODE_DPAD_LEFT
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT
    private val joystick = InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_GAMEPAD

    @Test
    fun stickMadeDpadKeysAreNotPresses() {
        assertTrue(PadLive.isMadeUpDpad(up, joystick, 0, 0))
        assertTrue(PadLive.isMadeUpDpad(left, InputDevice.SOURCE_JOYSTICK, 0, KeyEvent.FLAG_FALLBACK))
        assertTrue(PadLive.isMadeUpDpad(down, InputDevice.SOURCE_DPAD, 0, KeyEvent.FLAG_FALLBACK))
    }

    @Test
    fun realDpadKeysArePresses() {
        assertFalse(PadLive.isMadeUpDpad(up, joystick, 103, 0))
        assertFalse(PadLive.isMadeUpDpad(up, joystick or InputDevice.SOURCE_DPAD, 0, 0))
        assertFalse(PadLive.isMadeUpDpad(right, InputDevice.SOURCE_KEYBOARD, 0, 0))
        assertFalse(PadLive.isMadeUpDpad(KeyEvent.KEYCODE_BUTTON_A, joystick, 0, 0))
    }

    @Test
    fun hatAxesPressAndReleaseTheDpad() {
        val live = PadLive()
        assertEquals(emptyList<Pair<Int, Boolean>>(), live.hat(1, 0.2f, -0.4f))
        assertEquals(listOf(right to true), live.hat(1, 1f, 0f))
        assertEquals(listOf(right to false, left to true, up to true), live.hat(1, -1f, -1f))
        assertEquals(listOf(left to false, up to false, down to true), live.hat(1, 0f, 1f))
        assertEquals(listOf(down to false), live.hat(1, 0f, 0f))
    }

    @Test
    fun hatAndDpadKeyOfOneControllerMerge() {
        val live = PadLive()
        val (code, pressed) = live.hat(1, 0f, -1f).single()
        assertEquals(true, live.button(1, code, PadLive.HAT, pressed))
        assertNull(live.button(1, up, PadLive.KEY, true))
        assertEquals(listOf(up), live.pressed)
        val (c2, p2) = live.hat(1, 0f, 0f).single()
        assertNull(live.button(1, c2, PadLive.HAT, p2))
        assertEquals(false, live.button(1, up, PadLive.KEY, false))
        assertEquals(emptyList<Int>(), live.pressed)
    }

    @Test
    fun aUsedPressStaysUsedUntilEverySourceLetsGo() {
        val live = PadLive()
        val l2 = KeyEvent.KEYCODE_BUTTON_L2
        assertEquals(true, live.button(1, l2, PadLive.ANALOG, true))
        live.markUsed(1, l2, true)
        assertNull(live.button(1, l2, PadLive.KEY, true))
        assertTrue(live.used(1, l2))
        assertNull(live.button(1, l2, PadLive.ANALOG, false))
        assertTrue(live.used(1, l2))
        assertEquals(false, live.button(1, l2, PadLive.KEY, false))
        assertFalse(live.used(1, l2))
        assertFalse(live.used(2, l2))
    }

    @Test
    fun clearForgetsEverythingHeld() {
        val live = PadLive()
        live.button(1, KeyEvent.KEYCODE_BUTTON_A, PadLive.KEY, true)
        live.markUsed(1, KeyEvent.KEYCODE_BUTTON_A, true)
        live.triggers(1f, 0f, device = 1)
        live.hat(1, 1f, 0f)
        live.clear()
        assertEquals(emptyList<Int>(), live.pressed)
        assertFalse(live.used(1, KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(0f, live.leftTrigger)
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_L2 to true), live.triggers(1f, 0f, device = 1))
        assertEquals(listOf(right to true), live.hat(1, 1f, 0f))
    }

    private fun axes(vararg ranges: Pair<Int, Pair<Float, Float>>) = ranges.toMap().let { m -> PadAxes.resolve { m[it] } }

    private val unit = 0f to 1f
    private val full = -1f to 1f

    @Test
    fun padWithTriggerAxesUsesZAndRzForTheRightStick() {
        val a = axes(
            MotionEvent.AXIS_Z to full, MotionEvent.AXIS_RZ to full, MotionEvent.AXIS_RX to full, MotionEvent.AXIS_RY to full,
            MotionEvent.AXIS_LTRIGGER to unit, MotionEvent.AXIS_RTRIGGER to unit, MotionEvent.AXIS_BRAKE to unit,
            MotionEvent.AXIS_GAS to unit,
        )
        assertEquals(MotionEvent.AXIS_Z, a.rightX)
        assertEquals(MotionEvent.AXIS_RZ, a.rightY)
        assertEquals(listOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE), a.leftTrigger.map { it.axis })
        assertEquals(listOf(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS), a.rightTrigger.map { it.axis })
    }

    @Test
    fun padWithRxRyAndNoTriggerAxesReadsTriggersFromZAndRz() {
        val a = axes(MotionEvent.AXIS_Z to full, MotionEvent.AXIS_RZ to full, MotionEvent.AXIS_RX to full, MotionEvent.AXIS_RY to full)
        assertEquals(MotionEvent.AXIS_RX, a.rightX)
        assertEquals(MotionEvent.AXIS_RY, a.rightY)
        assertEquals(listOf(MotionEvent.AXIS_Z), a.leftTrigger.map { it.axis })
        assertEquals(listOf(MotionEvent.AXIS_RZ), a.rightTrigger.map { it.axis })
        assertEquals(0f, a.leftTrigger.single().scale(-1f))
        assertEquals(1f, a.leftTrigger.single().scale(1f))
    }

    @Test
    fun padWithOnlyZAndRzUsesThemForTheStick() {
        val a = axes(MotionEvent.AXIS_Z to full, MotionEvent.AXIS_RZ to full, MotionEvent.AXIS_LTRIGGER to unit, MotionEvent.AXIS_RTRIGGER to unit)
        assertEquals(MotionEvent.AXIS_Z, a.rightX)
        assertEquals(MotionEvent.AXIS_RZ, a.rightY)
    }

    @Test
    fun padWithTriggersAndOnlyRxRyUsesRxRyForTheStick() {
        val a = axes(MotionEvent.AXIS_RX to full, MotionEvent.AXIS_RY to full, MotionEvent.AXIS_LTRIGGER to unit, MotionEvent.AXIS_RTRIGGER to unit)
        assertEquals(MotionEvent.AXIS_RX, a.rightX)
        assertEquals(MotionEvent.AXIS_RY, a.rightY)
        assertEquals(listOf(MotionEvent.AXIS_LTRIGGER), a.leftTrigger.map { it.axis })
    }

    @Test
    fun unknownPadKeepsTheUsualAxes() {
        assertEquals(PadAxes.DEFAULT, PadAxes.of(null))
        assertEquals(MotionEvent.AXIS_Z, axes().rightX)
        assertEquals(PadAxes.DEFAULT.leftTrigger, axes().leftTrigger)
    }

    @Test
    fun triggersAreScaledToZeroToOne() {
        val r = PadAxes.Range(MotionEvent.AXIS_LTRIGGER, -1f, 1f)
        assertEquals(0f, r.scale(-1f))
        assertEquals(0.5f, r.scale(0f))
        assertEquals(1f, r.scale(1f))
        assertEquals(1f, r.scale(3f))
        assertEquals(0.4f, PadAxes.Range(MotionEvent.AXIS_LTRIGGER, 0f, 0f).scale(0.4f))
    }

    @Test
    fun anUnsentTriggerRestingAtMinusOneReadsReleased() {
        val live = PadLive()
        val z = PadAxes.Range(MotionEvent.AXIS_Z, -1f, 1f)
        val rz = PadAxes.Range(MotionEvent.AXIS_RZ, -1f, 1f)
        assertEquals(0f, live.trigger(1, z, 0f))
        assertEquals(0f, live.trigger(1, z, -1f))
        assertEquals(0.5f, live.trigger(1, z, 0f))
        assertEquals(0f, live.trigger(1, rz, 0f))
        assertEquals(0.9f, live.trigger(2, z, 0.8f), 1e-6f)
        assertEquals(0.5f, live.trigger(2, z, 0f))
        live.clear()
        assertEquals(0f, live.trigger(1, z, 0f))
        assertEquals(0f, live.trigger(2, z, 0f))
    }

    @Test
    fun aZeroToOneTriggerReadsItsValueStraightAway() {
        val live = PadLive()
        val l = PadAxes.Range(MotionEvent.AXIS_LTRIGGER, 0f, 1f)
        assertEquals(0f, live.trigger(1, l, 0f))
        assertEquals(0.4f, live.trigger(1, l, 0.4f))
    }

    private val base: Window.Callback = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(Window.Callback::class.java),
    ) { _, m, _ -> if (m.returnType == java.lang.Boolean.TYPE) false else null } as Window.Callback

    @Test
    fun watchersLeaveInAnyOrder() {
        val w1 = Watcher(base, PadLive())
        var top: Window.Callback? = w1
        val w2 = Watcher(top!!, PadLive())
        top = w2
        top = unlink(top, w1)
        assertSame(w2, top)
        assertSame(base, w2.inner)
        assertTrue(w1.detached)
        top = unlink(top, w2)
        assertSame(base, top)
    }

    @Test
    fun watchersLeaveInReverseOrder() {
        val w1 = Watcher(base, PadLive())
        val w2 = Watcher(w1, PadLive())
        var top: Window.Callback? = unlink(w2, w2)
        assertSame(w1, top)
        top = unlink(top, w1)
        assertSame(base, top)
    }

    @Test
    fun aWatcherUnderSomeoneElsesWrapperOnlyPassesEventsOn() {
        val w1 = Watcher(base, PadLive())
        val foreign = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Window.Callback::class.java)) { _, _, _ -> null } as Window.Callback
        assertSame(foreign, unlink(foreign, w1))
        assertTrue(w1.detached)
    }
}
