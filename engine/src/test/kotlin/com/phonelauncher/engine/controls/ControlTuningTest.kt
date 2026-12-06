package com.phonelauncher.engine.controls

import android.view.KeyEvent
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ControlTuningTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun settingsSurviveASaveAndClampBadValues() {
        val store = ControlSettingsStore(tmp.newFile("settings.json"))
        val s = ControlSettings(longPressMs = 600, gyro = true, gyroInvertY = true, blockedHalf = BlockedHalf.LEFT,
            pad = PadSettings(worldMap = mapOf(KeyEvent.KEYCODE_BUTTON_A to K.GLFW_KEY_E.toInt())))
        store.save(s)
        assertEquals(s, store.load())
        store.save(s.copy(longPressMs = 5, buttonScale = 9f))
        val loaded = store.load()
        assertEquals(100, loaded.longPressMs)
        assertEquals(2.5f, loaded.buttonScale)
        assertEquals(ControlSettings(), ControlSettingsStore(tmp.root.resolve("missing.json")).load())
    }

    @Test fun longPressDelayDecidesBetweenUseAndBreak() {
        val sink = FakeSink()
        val area = TouchArea(sink, slop = 10f, scrollStep = 20f, longPressMs = 600)
        area.down(100f, 100f, 0)
        area.up(400)
        assertEquals(listOf("mouse 1 down", "mouse 1 up"), sink.take())
        area.down(100f, 100f, 1000)
        area.tick(1700)
        area.up(1800)
        assertEquals(listOf("mouse 0 down", "mouse 0 up"), sink.take())
    }

    @Test fun withGesturesOffATouchOnlyTurnsTheCamera() {
        val sink = FakeSink()
        val area = TouchArea(sink, slop = 10f, scrollStep = 20f)
        area.gestures = false
        area.down(100f, 100f, 0)
        area.up(50)
        area.down(100f, 100f, 100)
        area.tick(1000)
        area.move(140f, 100f, 1100)
        area.up(1200)
        assertEquals(listOf("by 40,0"), sink.take())
    }

    @Test fun mouseModeMovesThePointerLikeATouchpad() {
        val sink = FakeSink(grabbing = false)
        val area = TouchArea(sink, slop = 10f, scrollStep = 20f)
        area.mouseMode = true
        area.mouseSpeed = 2f
        area.setBounds(1000f, 500f)
        area.down(900f, 400f, 0)
        area.move(930f, 410f, 50)
        area.up(100)
        assertEquals(listOf("to 500,250", "to 560,270"), sink.take())
        area.down(10f, 10f, 200)
        area.up(250)
        assertEquals(listOf("to 560,270", "mouse 0 down", "mouse 0 up"), sink.take())
        area.down(10f, 10f, 300)
        area.secondDown(50f)
        area.secondUp()
        area.up(350)
        assertEquals(listOf("to 560,270", "mouse 1 down", "mouse 1 up"), sink.take())
    }

    @Test fun gyroTurnsWithTheScreenAndHonoursInvertAndSensitivity() {
        val sink = FakeSink()
        val aim = GyroAim(sink).apply { smoothing = 0f }
        // Landscape (rotation 1): turning around the device's X axis is turning around the screen's up axis.
        aim.sample(1f, 0f, 0f, rotation = 1, dtSec = 0.1f)
        assertEquals(listOf("by -38,0"), sink.take())
        aim.sample(0f, 1f, 0f, rotation = 1, dtSec = 0.1f)
        assertEquals(listOf("by 0,38"), sink.take())
        aim.invertY = true
        aim.sensitivity = 2f
        aim.sample(0f, 1f, 0f, rotation = 1, dtSec = 0.1f)
        assertEquals(listOf("by 0,-76"), sink.take())
        sink.grabbing = false
        aim.sample(1f, 1f, 0f, rotation = 1, dtSec = 0.1f)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun remappedButtonsAndAnalogTriggersFollowTheMap() {
        val sink = FakeSink()
        val pad = Gamepad(sink, cursorSpeed = 10f)
        pad.settings = PadSettings(worldMap = mapOf(KeyEvent.KEYCODE_BUTTON_A to K.GLFW_KEY_E.toInt(), KeyEvent.KEYCODE_BUTTON_R2 to K.GLFW_KEY_F.toInt()))
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, false)
        pad.axes(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f)
        pad.axes(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(listOf("key ${K.GLFW_KEY_E} down", "key ${K.GLFW_KEY_E} up", "key ${K.GLFW_KEY_F} down", "key ${K.GLFW_KEY_F} up"), sink.take())
    }

    @Test fun aLargerDeadzoneNeedsAFurtherPushToWalk() {
        val sink = FakeSink()
        val pad = Gamepad(sink, cursorSpeed = 10f)
        pad.settings = PadSettings(leftDeadzone = 2f)
        pad.axes(0f, -0.5f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertTrue(sink.take().isEmpty())
        pad.axes(0f, -0.8f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(listOf("key ${K.GLFW_KEY_W} down"), sink.take())
    }

    @Test fun passthroughWritesTheGlfwGamepadState() {
        val buttons = ByteBuffer.allocateDirect(15)
        val axes = ByteBuffer.allocateDirect(24).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val pad = DirectPad(buttons, axes)
        assertTrue(pad.button(KeyEvent.KEYCODE_BUTTON_A, true))
        pad.button(KeyEvent.KEYCODE_BUTTON_START, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_R2, true)
        pad.axes(0.5f, -1f, 0f, 0.25f, 0f, 1f, -1f, 0f)
        assertEquals(1.toByte(), buttons.get(0))
        assertEquals(1.toByte(), buttons.get(7))
        assertEquals(1.toByte(), buttons.get(DirectPad.DPAD_LEFT))
        assertEquals(-1f, axes.get(DirectPad.AXIS_LY))
        assertEquals(1f, axes.get(DirectPad.AXIS_RT))
        assertEquals(false, pad.button(KeyEvent.KEYCODE_VOLUME_UP, true))
        pad.release()
        assertEquals(0.toByte(), buttons.get(0))
        assertEquals(0f, axes.get(DirectPad.AXIS_LX))
    }
}
