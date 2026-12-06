package com.phonelauncher.engine.controls

import android.view.MotionEvent

/**
 * Turns a captured touchpad's finger positions into movement. The first finger down steers; when it lifts, the
 * next one takes over from where it already is, so the view never jumps.
 */
class TouchpadDeltas {
    private val last = HashMap<Int, FloatArray>()

    /** How far the steering finger moved since the last event, or null when nothing moved. */
    fun delta(e: MotionEvent): Pair<Float, Float>? {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                last.clear()
                remember(e)
                return null
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                remember(e)
                return null
            }
            MotionEvent.ACTION_POINTER_UP -> {
                remember(e)
                last.remove(e.getPointerId(e.actionIndex))
                return null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                last.clear()
                return null
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount == 0) return null
                val prev = last[e.getPointerId(0)]
                val dx = if (prev == null) 0f else e.getX(0) - prev[0]
                val dy = if (prev == null) 0f else e.getY(0) - prev[1]
                remember(e)
                return if (dx == 0f && dy == 0f) null else dx to dy
            }
            else -> return null
        }
    }

    private fun remember(e: MotionEvent) {
        for (i in 0 until e.pointerCount) last[e.getPointerId(i)] = floatArrayOf(e.getX(i), e.getY(i))
    }
}
