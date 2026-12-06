package com.phonelauncher.engine.controls

import android.view.KeyEvent
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A game controller played as keyboard and mouse, so it works on every Minecraft version without mods.
 * In the world it follows Bedrock's controller layout: left stick walks (WASD), right stick turns, A jumps, B sneaks,
 * X swaps hands, Y opens the inventory, the triggers break and use, the bumpers change slot, Start pauses,
 * Select shows the player list, the left stick click sprints, the D-pad switches the camera, drops, changes slot
 * left and opens chat. On a screen with a cursor: the left stick moves the cursor, the right stick scrolls up and down,
 * A clicks, X right-clicks, B goes back, the bumpers scroll.
 */
class Gamepad(private val sink: InputSink, private val cursorSpeed: Float) {
    var settings = PadSettings()
    private val leftDead get() = DEAD * settings.leftDeadzone
    private val rightDead get() = DEAD * settings.rightDeadzone
    private val walk get() = (WALK * settings.leftDeadzone).coerceAtMost(0.9f)
    /** What each held button sends, by controller and button, so two controllers never let go of each other's keys. */
    private val held = HashMap<Long, Int>()
    private var moveKeys = emptySet<Int>()
    private val triggerL = Trigger()
    private val triggerR = Trigger()
    /** The walking stick's position, after [PadSettings.swapSticks]. */
    var lx = 0f; private set
    var ly = 0f; private set
    /** The turning stick's position, after [PadSettings.swapSticks]. */
    var rx = 0f; private set
    var ry = 0f; private set
    private var scrollAcc = 0f

    /** A button that opens chat or a command line in the world was pressed. */
    var onTypingKey: () -> Unit = {}

    /** Whether a stick is pushed, so the caller keeps calling [frame]. */
    val moving: Boolean get() = hypot(rx, ry) > rightDead || (!sink.grabbing && hypot(lx, ly) > leftDead)

    /** Whether [keyCode] on [device] is pressed and sending its key. */
    fun holds(keyCode: Int, device: Int = AXES): Boolean = slot(device, keyCode) in held

    /**
     * A button press or release; the release sends what the press sent even if a screen opened in between.
     * LT and RT count as pressed while their button or their axis is, so a pad that sends both acts once.
     */
    fun button(keyCode: Int, down: Boolean, device: Int = AXES): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_L2 -> { if (triggerL.digital(down)) press(keyCode, triggerL.pressed, AXES); true }
        KeyEvent.KEYCODE_BUTTON_R2 -> { if (triggerR.digital(down)) press(keyCode, triggerR.pressed, AXES); true }
        else -> press(keyCode, down, device)
    }

    private fun press(keyCode: Int, down: Boolean, device: Int = AXES): Boolean {
        val slot = slot(device, keyCode)
        if (!down) {
            val code = held.remove(slot) ?: return consumes(keyCode)
            if (code !in held.values) ControlKeys.send(sink, code, false)
            return true
        }
        if (slot in held) return true
        val code = if (sink.grabbing) settings.world(keyCode) else settings.menu(keyCode)
        if (code == ControlKeys.NONE) return consumes(keyCode)
        if (sink.grabbing && (code == K.GLFW_KEY_T.toInt() || code == K.GLFW_KEY_SLASH.toInt())) onTypingKey()
        // Controller bumpers change slots as they are pressed; on-screen scroll buttons wait for release, as in Pojav.
        if (code == ControlKeys.SCROLL_UP || code == ControlKeys.SCROLL_DOWN) {
            ControlKeys.send(sink, code, false)
            held[slot] = ControlKeys.NONE
        } else {
            if (code !in held.values) ControlKeys.send(sink, code, true)
            held[slot] = code
        }
        return true
    }

    /** An unmapped Share button goes on to the system; other unmapped controller buttons stop here. */
    private fun consumes(keyCode: Int) = keyCode != KeyEvent.KEYCODE_MEDIA_RECORD && isPadButton(keyCode)

    /** Whether these axes are in use: a stick out of its dead zone, a trigger pulled or the hat pushed. */
    fun engaged(s: PadAxes.State): Boolean =
        hypot(s.lx, s.ly) > (if (settings.swapSticks) rightDead else leftDead) ||
            hypot(s.rx, s.ry) > (if (settings.swapSticks) leftDead else rightDead) ||
            s.lt > Trigger.RELEASE || s.rt > Trigger.RELEASE || abs(s.hatX) > 0.5f || abs(s.hatY) > 0.5f

    fun axes(s: PadAxes.State): Boolean = axes(s.lx, s.ly, s.rx, s.ry, s.lt, s.rt, s.hatX, s.hatY)

    /** Returns true when a key or button changed: a walking key, a trigger or the hat. */
    fun axes(leftX: Float, leftY: Float, rightX: Float, rightY: Float, lt: Float, rt: Float, hatX: Float, hatY: Float): Boolean {
        val swap = settings.swapSticks
        lx = if (swap) rightX else leftX
        ly = if (swap) rightY else leftY
        rx = if (swap) leftX else rightX
        ry = if (swap) leftY else rightY
        if (abs(ry) <= rightDead) scrollAcc = 0f
        var changed = walkKeys()
        if (triggerL.analog(lt)) { press(KeyEvent.KEYCODE_BUTTON_L2, triggerL.pressed); changed = true }
        if (triggerR.analog(rt)) { press(KeyEvent.KEYCODE_BUTTON_R2, triggerR.pressed); changed = true }
        changed = hat(KeyEvent.KEYCODE_DPAD_LEFT, hatX < -0.5f) or changed
        changed = hat(KeyEvent.KEYCODE_DPAD_RIGHT, hatX > 0.5f) or changed
        changed = hat(KeyEvent.KEYCODE_DPAD_UP, hatY < -0.5f) or changed
        changed = hat(KeyEvent.KEYCODE_DPAD_DOWN, hatY > 0.5f) or changed
        return changed
    }

    /** The game took or let go of the mouse: walking keys follow the stick only in the world. */
    fun onGrabChanged() {
        scrollAcc = 0f
        walkKeys()
    }

    private fun walkKeys(): Boolean {
        val want = if (sink.grabbing) buildSet {
            if (ly < -walk) add(K.GLFW_KEY_W.toInt())
            if (ly > walk) add(K.GLFW_KEY_S.toInt())
            if (lx < -walk) add(K.GLFW_KEY_A.toInt())
            if (lx > walk) add(K.GLFW_KEY_D.toInt())
        } else emptySet()
        if (want == moveKeys) return false
        for (k in moveKeys - want) sink.key(k, false)
        for (k in want - moveKeys) sink.key(k, true)
        moveKeys = want
        return true
    }

    private fun hat(keyCode: Int, down: Boolean): Boolean {
        if (down == (slot(AXES, keyCode) in held)) return false
        press(keyCode, down)
        return true
    }

    /** Turns the camera or moves the cursor for [dtMs] of stick deflection. */
    fun frame(dtMs: Float) {
        val step = cursorSpeed * dtMs / 16f
        if (sink.grabbing) {
            val (x, y) = radial(rx, ry, rightDead) ?: return
            val look = step * settings.lookSpeed
            sink.cursorBy(x * look, (if (settings.invertY) -y else y) * look)
            return
        }
        radial(lx, ly, leftDead)?.let { (x, y) -> sink.cursorBy(x * step, y * step) }
        if (abs(ry) > rightDead) {
            scrollAcc += -ry * dtMs / 120f
            while (abs(scrollAcc) >= 1f) {
                val d = if (scrollAcc > 0) 1f else -1f
                sink.scroll(d)
                scrollAcc -= d
            }
        } else {
            scrollAcc = 0f
        }
    }

    /** Lets go of everything, for when the game loses focus or the controller goes away. */
    fun release() {
        for (k in moveKeys) sink.key(k, false)
        moveKeys = emptySet()
        triggerL.reset(); triggerR.reset()
        val codes = held.values.toSet()
        held.clear()
        for (code in codes) if (code != ControlKeys.NONE) ControlKeys.send(sink, code, false)
        lx = 0f; ly = 0f; rx = 0f; ry = 0f
        scrollAcc = 0f
    }

    /** A trigger pressed by its button, its axis or both; the axis presses past [PRESS] and lets go under [RELEASE]. */
    class Trigger {
        private var button = false
        private var axis = false
        val pressed: Boolean get() = button || axis

        /** Returns true when [pressed] changed. */
        fun digital(down: Boolean): Boolean {
            val before = pressed
            button = down
            return pressed != before
        }

        /** Returns true when [pressed] changed. */
        fun analog(value: Float): Boolean {
            val before = pressed
            axis = if (axis) value >= RELEASE else value > PRESS
            return pressed != before
        }

        fun reset() {
            button = false
            axis = false
        }

        companion object {
            const val PRESS = 0.5f
            const val RELEASE = 0.3f
        }
    }

    companion object {
        /** The device id the triggers and the hat are held under: their state is merged across controllers already. */
        const val AXES = -1
        private const val DEAD = 0.15f

        private fun slot(device: Int, keyCode: Int): Long = (device.toLong() shl 32) or (keyCode.toLong() and 0xFFFFFFFFL)
        private const val WALK = 0.35f

        /**
         * A stick past its dead zone, scaled so its reach starts at 0 just outside the zone and is curved for fine aim.
         * Null inside the zone.
         */
        fun radial(x: Float, y: Float, dead: Float): Pair<Float, Float>? {
            val mag = hypot(x, y)
            if (mag <= dead || mag == 0f) return null
            val s = ((mag - dead) / (1f - dead)).coerceIn(0f, 1f)
            val k = s * s / mag
            return x * k to y * k
        }

        fun worldButton(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> K.GLFW_KEY_SPACE.toInt()
            KeyEvent.KEYCODE_BUTTON_B -> K.GLFW_KEY_LEFT_SHIFT.toInt()
            KeyEvent.KEYCODE_BUTTON_X -> K.GLFW_KEY_F.toInt()
            KeyEvent.KEYCODE_BUTTON_Y -> K.GLFW_KEY_E.toInt()
            KeyEvent.KEYCODE_BUTTON_L1 -> ControlKeys.SCROLL_DOWN
            KeyEvent.KEYCODE_BUTTON_R1 -> ControlKeys.SCROLL_UP
            KeyEvent.KEYCODE_BUTTON_L2 -> ControlKeys.MOUSE_RIGHT
            KeyEvent.KEYCODE_BUTTON_R2 -> ControlKeys.MOUSE_LEFT
            KeyEvent.KEYCODE_BUTTON_THUMBL -> K.GLFW_KEY_LEFT_CONTROL.toInt()
            KeyEvent.KEYCODE_BUTTON_THUMBR -> K.GLFW_KEY_F5.toInt()
            KeyEvent.KEYCODE_BUTTON_START -> K.GLFW_KEY_ESCAPE.toInt()
            KeyEvent.KEYCODE_BUTTON_SELECT -> K.GLFW_KEY_TAB.toInt()
            KeyEvent.KEYCODE_DPAD_UP -> K.GLFW_KEY_F5.toInt()
            KeyEvent.KEYCODE_DPAD_DOWN -> K.GLFW_KEY_Q.toInt()
            KeyEvent.KEYCODE_DPAD_LEFT -> ControlKeys.SCROLL_DOWN
            KeyEvent.KEYCODE_DPAD_RIGHT -> K.GLFW_KEY_T.toInt()
            else -> ControlKeys.NONE
        }

        fun menuButton(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_R2 -> ControlKeys.MOUSE_LEFT
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_L2 -> ControlKeys.MOUSE_RIGHT
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_START -> K.GLFW_KEY_ESCAPE.toInt()
            KeyEvent.KEYCODE_BUTTON_Y -> K.GLFW_KEY_E.toInt()
            KeyEvent.KEYCODE_BUTTON_L1 -> ControlKeys.SCROLL_DOWN
            KeyEvent.KEYCODE_BUTTON_R1 -> ControlKeys.SCROLL_UP
            KeyEvent.KEYCODE_DPAD_UP -> K.GLFW_KEY_UP.toInt()
            KeyEvent.KEYCODE_DPAD_DOWN -> K.GLFW_KEY_DOWN.toInt()
            KeyEvent.KEYCODE_DPAD_LEFT -> K.GLFW_KEY_LEFT.toInt()
            KeyEvent.KEYCODE_DPAD_RIGHT -> K.GLFW_KEY_RIGHT.toInt()
            else -> ControlKeys.NONE
        }

        /** Controller buttons beyond [remappable]: extra face buttons, numbered buttons and the Share button. */
        val extraButtons: List<Int> = listOf(KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z, KeyEvent.KEYCODE_MEDIA_RECORD) +
            (KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16)

        /** Every button a remap can hold. */
        fun canRemap(keyCode: Int): Boolean = keyCode in remappable || isPadButton(keyCode)

        /** A controller's own button, as [KeyEvent.isGamepadButton] has them, plus the Share button. */
        fun isPadButton(keyCode: Int): Boolean =
            keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
                keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ||
                keyCode == KeyEvent.KEYCODE_MEDIA_RECORD

        /** The buttons the remap screen lists, in the order it lists them. */
        val remappable = listOf(
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        )

        fun buttonName(keyCode: Int): String = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> "A"
            KeyEvent.KEYCODE_BUTTON_B -> "B"
            KeyEvent.KEYCODE_BUTTON_X -> "X"
            KeyEvent.KEYCODE_BUTTON_Y -> "Y"
            KeyEvent.KEYCODE_BUTTON_L1 -> "LB"
            KeyEvent.KEYCODE_BUTTON_R1 -> "RB"
            KeyEvent.KEYCODE_BUTTON_L2 -> "LT"
            KeyEvent.KEYCODE_BUTTON_R2 -> "RT"
            KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"
            KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
            KeyEvent.KEYCODE_BUTTON_START -> "Start"
            KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"
            KeyEvent.KEYCODE_DPAD_UP -> "D-pad up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "D-pad down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "D-pad left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "D-pad right"
            KeyEvent.KEYCODE_BUTTON_C -> "C"
            KeyEvent.KEYCODE_BUTTON_Z -> "Z"
            KeyEvent.KEYCODE_BUTTON_MODE -> "Guide"
            KeyEvent.KEYCODE_MEDIA_RECORD -> "Share"
            in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 -> "Button ${keyCode - KeyEvent.KEYCODE_BUTTON_1 + 1}"
            else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
        }
    }
}
