package com.phonelauncher.engine.controls

import android.view.InputDevice
import android.view.MotionEvent
import java.util.concurrent.ConcurrentHashMap

/**
 * Which axes a controller reports its right stick and triggers on. Controllers disagree: Xbox and DualSense pads send
 * the right stick on Z and RZ with triggers of their own, generic HID pads send it on RX and RY with the triggers on
 * Z and RZ, and some triggers rest at -1. Mappings are kept per device id until [forget].
 */
object PadAxes {
    /** An axis's range as the device reports it. */
    data class Range(val min: Float, val max: Float)

    data class Trigger(val axis: Int, val range: Range)

    data class Mapping(val rightX: Int, val rightY: Int, val left: Trigger?, val right: Trigger?)

    /** One controller's axes, with triggers from 0 (released) to 1 (fully pulled). */
    data class State(
        val lx: Float = 0f, val ly: Float = 0f,
        val rx: Float = 0f, val ry: Float = 0f,
        val lt: Float = 0f, val rt: Float = 0f,
        val hatX: Float = 0f, val hatY: Float = 0f,
    )

    private val UNIT = Range(0f, 1f)

    /** What a device without motion ranges gets: the layout most controllers use. */
    val DEFAULT = Mapping(
        MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
        Trigger(MotionEvent.AXIS_LTRIGGER, UNIT), Trigger(MotionEvent.AXIS_RTRIGGER, UNIT),
    )

    private val cache = ConcurrentHashMap<Int, Mapping>()

    /** (device, axis) pairs of triggers resting below 0 that have reported a value other than 0. */
    private val moved = ConcurrentHashMap.newKeySet<Long>()

    /** Picks the axes from the ranges a device reports; [range] is null for an axis the device lacks. */
    fun mapping(range: (Int) -> Range?): Mapping {
        fun has(axis: Int) = range(axis) != null
        val zStick = has(MotionEvent.AXIS_Z) && has(MotionEvent.AXIS_RZ)
        val rStick = has(MotionEvent.AXIS_RX) && has(MotionEvent.AXIS_RY)
        val ownTriggers = has(MotionEvent.AXIS_LTRIGGER) || has(MotionEvent.AXIS_RTRIGGER) ||
            has(MotionEvent.AXIS_BRAKE) || has(MotionEvent.AXIS_GAS)
        val useZ = zStick && (ownTriggers || !rStick) || (!zStick && !rStick)
        val (rightX, rightY) = if (useZ) MotionEvent.AXIS_Z to MotionEvent.AXIS_RZ else MotionEvent.AXIS_RX to MotionEvent.AXIS_RY
        val (spareL, spareR) = if (useZ) MotionEvent.AXIS_RX to MotionEvent.AXIS_RY else MotionEvent.AXIS_Z to MotionEvent.AXIS_RZ
        fun trigger(vararg axes: Int): Trigger? = axes.asSequence().mapNotNull { a -> range(a)?.let { Trigger(a, it) } }.firstOrNull()
        return Mapping(
            rightX, rightY,
            trigger(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE, spareL),
            trigger(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS, spareR),
        )
    }

    /** A trigger's raw value as 0..1 over its range, so one resting at -1 reads 0. */
    fun trigger(value: Float, range: Range): Float {
        val span = range.max - range.min
        if (span <= 0f) return value.coerceIn(0f, 1f)
        return ((value - range.min) / span).coerceIn(0f, 1f)
    }

    /**
     * [t]'s value on [deviceId] as 0..1. Android reads an axis as 0 until the controller first sends it, which is half
     * pulled on a -1..1 trigger, so such a trigger reads 0 until it reports anything other than 0.
     */
    fun trigger(deviceId: Int, t: Trigger, value: Float): Float {
        if (t.range.min < 0f) {
            val key = deviceId.toLong() shl 32 or (t.axis.toLong() and 0xffffffffL)
            if (value != 0f) moved.add(key) else if (key !in moved) return 0f
        }
        return trigger(value, t.range)
    }

    /** Reads a mapped controller's axes through [axis]. */
    fun read(deviceId: Int, m: Mapping, axis: (Int) -> Float) = State(
        lx = axis(MotionEvent.AXIS_X), ly = axis(MotionEvent.AXIS_Y),
        rx = axis(m.rightX), ry = axis(m.rightY),
        lt = m.left?.let { trigger(deviceId, it, axis(it.axis)) } ?: 0f,
        rt = m.right?.let { trigger(deviceId, it, axis(it.axis)) } ?: 0f,
        hatX = axis(MotionEvent.AXIS_HAT_X), hatY = axis(MotionEvent.AXIS_HAT_Y),
    )

    fun of(device: InputDevice): Mapping = mapping { a ->
        (device.getMotionRange(a, InputDevice.SOURCE_JOYSTICK) ?: device.getMotionRange(a))?.let { Range(it.min, it.max) }
    }

    fun mappingFor(deviceId: Int, device: InputDevice?): Mapping {
        cache[deviceId]?.let { return it }
        val m = device?.let(::of) ?: return DEFAULT
        cache[deviceId] = m
        return m
    }

    /** A joystick event's axes, mapped for the device it came from. */
    fun read(e: MotionEvent): State = read(e.deviceId, mappingFor(e.deviceId, e.device), e::getAxisValue)

    /** Drops a device's mapping and what its triggers reported, for when it is removed or changes. */
    fun forget(deviceId: Int) {
        cache.remove(deviceId)
        moved.removeIf { (it ushr 32).toInt() == deviceId }
    }
}
