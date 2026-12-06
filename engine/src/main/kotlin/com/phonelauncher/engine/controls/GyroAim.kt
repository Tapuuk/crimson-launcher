package com.phonelauncher.engine.controls

/**
 * Turns gyroscope readings into camera movement while the mouse is grabbed. Readings are in the device's axes
 * (rad/s); [rotation] is the display rotation in quarter turns, so turning the phone the way the screen faces turns
 * the camera the same way. At sensitivity 1 a full turn of the phone is about a full turn in game at Minecraft's
 * default mouse sensitivity (0.15° per window pixel).
 */
class GyroAim(private val sink: InputSink) {
    var sensitivity = 1f
    var smoothing = 0.5f
    var invertX = false
    var invertY = false
    /** Window pixels per view pixel, so the turn rate does not depend on the resolution. */
    var windowScale = 1f

    private var vx = 0f
    private var vy = 0f
    private var restX = 0f
    private var restY = 0f

    fun sample(wx: Float, wy: Float, wz: Float, rotation: Int, dtSec: Float) {
        if (!sink.grabbing || dtSec <= 0f) {
            reset()
            return
        }
        // Angular speed around the screen's right and up axes.
        val (right, up) = when (rotation and 3) {
            1 -> -wy to wx
            2 -> -wx to -wy
            3 -> wy to -wx
            else -> wx to wy
        }
        val keep = smoothing.coerceIn(0f, 0.9f)
        vx = vx * keep + (-up) * (1 - keep)
        vy = vy * keep + (-right) * (1 - keep)
        val k = PX_PER_RAD * sensitivity / windowScale.coerceAtLeast(0.01f) * dtSec
        var dx = vx * k * (if (invertX) -1 else 1) + restX
        var dy = vy * k * (if (invertY) -1 else 1) + restY
        // Keep fractions of a pixel for the next sample so slow turns still move.
        restX = dx - dx.toInt()
        restY = dy - dy.toInt()
        dx -= restX
        dy -= restY
        if (dx != 0f || dy != 0f) sink.cursorBy(dx, dy)
    }

    fun reset() {
        vx = 0f; vy = 0f; restX = 0f; restY = 0f
    }

    companion object {
        /** 1 rad is 57.3°, 382 window pixels at 0.15° each. */
        const val PX_PER_RAD = 382f
    }
}
