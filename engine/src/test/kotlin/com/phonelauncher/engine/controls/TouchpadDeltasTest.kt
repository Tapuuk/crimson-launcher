package com.phonelauncher.engine.controls

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TouchpadDeltasTest {
    private val pad = TouchpadDeltas()

    private fun event(action: Int, vararg fingers: Triple<Int, Float, Float>): MotionEvent {
        val props = fingers.map { MotionEvent.PointerProperties().apply { id = it.first; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = fingers.map { MotionEvent.PointerCoords().apply { x = it.second; y = it.third } }
        return MotionEvent.obtain(0, 0, action, fingers.size, props.toTypedArray(), coords.toTypedArray(), 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    private fun pointer(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    @Test fun movesAreDifferencesNotPositions() {
        assertNull(pad.delta(event(MotionEvent.ACTION_DOWN, Triple(0, 500f, 300f))))
        assertEquals(10f to -5f, pad.delta(event(MotionEvent.ACTION_MOVE, Triple(0, 510f, 295f))))
        assertEquals(2f to 0f, pad.delta(event(MotionEvent.ACTION_MOVE, Triple(0, 512f, 295f))))
    }

    @Test fun aNewTouchStartsFromWhereTheFingerLands() {
        pad.delta(event(MotionEvent.ACTION_DOWN, Triple(0, 100f, 100f)))
        pad.delta(event(MotionEvent.ACTION_MOVE, Triple(0, 120f, 100f)))
        pad.delta(event(MotionEvent.ACTION_UP, Triple(0, 120f, 100f)))
        assertNull(pad.delta(event(MotionEvent.ACTION_DOWN, Triple(0, 900f, 50f))))
        assertEquals(1f to 1f, pad.delta(event(MotionEvent.ACTION_MOVE, Triple(0, 901f, 51f))))
    }

    @Test fun whenTheSteeringFingerLiftsTheOtherTakesOverWithoutAJump() {
        pad.delta(event(MotionEvent.ACTION_DOWN, Triple(0, 100f, 100f)))
        pad.delta(event(pointer(MotionEvent.ACTION_POINTER_DOWN, 1), Triple(0, 100f, 100f), Triple(1, 700f, 400f)))
        pad.delta(event(pointer(MotionEvent.ACTION_POINTER_UP, 0), Triple(0, 100f, 100f), Triple(1, 700f, 400f)))
        assertEquals(3f to 4f, pad.delta(event(MotionEvent.ACTION_MOVE, Triple(1, 703f, 404f))))
    }
}
