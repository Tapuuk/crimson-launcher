package com.phonelauncher.engine.controls

import android.view.MotionEvent
import com.phonelauncher.engine.controls.PadAxes.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PadAxesTest {
    private val stick = Range(-1f, 1f)
    private val unit = Range(0f, 1f)

    private fun device(vararg axes: Pair<Int, Range>): (Int) -> Range? { val m = axes.toMap(); return { m[it] } }

    private val base = arrayOf(MotionEvent.AXIS_X to stick, MotionEvent.AXIS_Y to stick, MotionEvent.AXIS_HAT_X to stick, MotionEvent.AXIS_HAT_Y to stick)

    @Test fun xboxTurnsOnZAndRzAndPullsItsOwnTriggers() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_LTRIGGER to unit, MotionEvent.AXIS_RTRIGGER to unit, MotionEvent.AXIS_BRAKE to unit, MotionEvent.AXIS_GAS to unit))
        assertEquals(MotionEvent.AXIS_Z, m.rightX)
        assertEquals(MotionEvent.AXIS_RZ, m.rightY)
        assertEquals(MotionEvent.AXIS_LTRIGGER, m.left!!.axis)
        assertEquals(MotionEvent.AXIS_RTRIGGER, m.right!!.axis)
    }

    @Test fun dualSenseWithRxAndRyStillTurnsOnZAndRz() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick,
            MotionEvent.AXIS_LTRIGGER to unit, MotionEvent.AXIS_RTRIGGER to unit))
        assertEquals(MotionEvent.AXIS_Z, m.rightX)
        assertEquals(MotionEvent.AXIS_LTRIGGER, m.left!!.axis)
    }

    @Test fun aPadWithOnlyBrakeAndGasUsesThemAsTriggers() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick, MotionEvent.AXIS_BRAKE to unit, MotionEvent.AXIS_GAS to unit))
        assertEquals(MotionEvent.AXIS_Z, m.rightX)
        assertEquals(MotionEvent.AXIS_BRAKE, m.left!!.axis)
        assertEquals(MotionEvent.AXIS_GAS, m.right!!.axis)
    }

    @Test fun switchProWithoutTriggerAxesTurnsOnZAndRz() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick))
        assertEquals(MotionEvent.AXIS_Z, m.rightX)
        assertEquals(MotionEvent.AXIS_RZ, m.rightY)
        assertNull(m.left)
        assertNull(m.right)
    }

    @Test fun aSwitchProOnRxAndRyTurnsThere() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick))
        assertEquals(MotionEvent.AXIS_RX, m.rightX)
        assertNull(m.left)
    }

    @Test fun aGenericHidPadTurnsOnRxAndRyAndPullsZAndRz() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick))
        assertEquals(MotionEvent.AXIS_RX, m.rightX)
        assertEquals(MotionEvent.AXIS_RY, m.rightY)
        assertEquals(MotionEvent.AXIS_Z, m.left!!.axis)
        assertEquals(MotionEvent.AXIS_RZ, m.right!!.axis)
        assertEquals(stick, m.left!!.range)
    }

    @Test fun triggersRestingAtMinusOneReadZero() {
        assertEquals(0f, PadAxes.trigger(-1f, stick), 1e-6f)
        assertEquals(0.5f, PadAxes.trigger(0f, stick), 1e-6f)
        assertEquals(1f, PadAxes.trigger(1f, stick), 1e-6f)
        assertEquals(0.25f, PadAxes.trigger(0.25f, unit), 1e-6f)
        assertEquals(0f, PadAxes.trigger(-0.2f, unit), 1e-6f)
        assertEquals(0.7f, PadAxes.trigger(0.7f, Range(0f, 0f)), 1e-6f)
    }

    @Test fun readingAGenericPadAtRestGivesNoTriggerAndNoTurn() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick))
        val raw = mapOf(MotionEvent.AXIS_Z to -1f, MotionEvent.AXIS_RZ to -1f, MotionEvent.AXIS_RX to 0.6f)
        val s = PadAxes.read(90, m) { raw[it] ?: 0f }
        PadAxes.forget(90)
        assertEquals(0f, s.lt, 1e-6f)
        assertEquals(0f, s.rt, 1e-6f)
        assertEquals(0.6f, s.rx, 1e-6f)
        assertEquals(0f, s.ry, 1e-6f)
    }

    @Test fun aDeviceWithoutRangesUsesTheCommonLayoutAndIsNotCached() {
        assertEquals(PadAxes.DEFAULT, PadAxes.mappingFor(77, null))
        PadAxes.forget(77)
        val none = PadAxes.mapping { null }
        assertEquals(MotionEvent.AXIS_Z, none.rightX)
        assertNull(none.left)
    }

    @Test fun anUnsentTriggerRestingAtMinusOneReadsReleased() {
        val t = PadAxes.Trigger(MotionEvent.AXIS_Z, stick)
        try {
            assertEquals(0f, PadAxes.trigger(91, t, 0f), 1e-6f)
            assertEquals(0f, PadAxes.trigger(91, t, -1f), 1e-6f)
            assertEquals(0.5f, PadAxes.trigger(91, t, 0f), 1e-6f)
            assertEquals(0f, PadAxes.trigger(91, PadAxes.Trigger(MotionEvent.AXIS_RZ, stick), 0f), 1e-6f)
            assertEquals(0.9f, PadAxes.trigger(92, t, 0.8f), 1e-6f)
            assertEquals(0.5f, PadAxes.trigger(92, t, 0f), 1e-6f)
            PadAxes.forget(91)
            assertEquals(0f, PadAxes.trigger(91, t, 0f), 1e-6f)
            assertEquals(0.5f, PadAxes.trigger(92, t, 0f), 1e-6f)
        } finally {
            PadAxes.forget(91)
            PadAxes.forget(92)
        }
    }

    @Test fun aZeroToOneTriggerReadsItsValueStraightAway() {
        val t = PadAxes.Trigger(MotionEvent.AXIS_LTRIGGER, unit)
        assertEquals(0f, PadAxes.trigger(93, t, 0f), 1e-6f)
        assertEquals(0.4f, PadAxes.trigger(93, t, 0.4f), 1e-6f)
        PadAxes.forget(93)
    }

    @Test fun anUntouchedGenericPadIsNotEngaged() {
        val m = PadAxes.mapping(device(*base, MotionEvent.AXIS_Z to stick, MotionEvent.AXIS_RZ to stick,
            MotionEvent.AXIS_RX to stick, MotionEvent.AXIS_RY to stick))
        val s = PadAxes.read(94, m) { 0f }
        PadAxes.forget(94)
        assertEquals(0f, s.lt, 1e-6f)
        assertEquals(0f, s.rt, 1e-6f)
    }
}
