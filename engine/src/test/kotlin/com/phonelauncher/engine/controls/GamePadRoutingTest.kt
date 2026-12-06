package com.phonelauncher.engine.controls

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.phonelauncher.engine.game.ControllerPanel
import com.phonelauncher.engine.game.PadTextKeyboard
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Controller input through the game window's controls, in the order the game Activity hands it over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowCallbackBridge::class], instrumentedPackages = ["org.lwjgl.glfw"])
class GamePadRoutingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val sink = FakeSink(grabbing = true)
    private val keyboardKeys = ArrayList<String>()
    private var panelOpens = 0
    private lateinit var controls: GameControls

    @Before fun setUp() {
        controls = GameControls(activity, tmp.root, 1f, sink = sink, instanceId = "test")
        controls.controllerPanel = ControllerPanel { a, _, _, _ ->
            panelOpens++
            object : ControllerPanel.Handle {
                override val view: View = View(a)
                override fun back() = false
                override fun close() {}
            }
        }
        controls.padTextKeyboard = PadTextKeyboard { a, _, _ ->
            object : PadTextKeyboard.Handle {
                override val view: View = View(a)
                override fun key(event: KeyEvent) {
                    keyboardKeys += "${Gamepad.buttonName(event.keyCode)} ${if (event.action == KeyEvent.ACTION_DOWN) "down" else "up"}"
                }
                override fun close() {}
            }
        }
        activity.setContentView(controls, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shadowOf(Looper.getMainLooper()).idle()
        sink.take()
    }

    @After fun tearDown() {
        activity.setContentView(View(activity))
    }

    private fun key(code: Int, down: Boolean, device: Int = 7): KeyEvent {
        val t = SystemClock.uptimeMillis()
        return KeyEvent(t, t, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0, device, 0, 0, InputDevice.SOURCE_GAMEPAD)
    }

    private fun motion(device: Int, vararg axes: Pair<Int, Float>, action: Int = MotionEvent.ACTION_MOVE): MotionEvent {
        val t = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_UNKNOWN }
        val coords = MotionEvent.PointerCoords().apply { for ((a, v) in axes) setAxisValue(a, v) }
        return MotionEvent.obtain(t, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, device, 0, InputDevice.SOURCE_JOYSTICK, 0)
    }

    /** As GameActivity.dispatchKeyEvent hands keys over outside a menu. */
    private fun press(code: Int, down: Boolean, device: Int = 7) {
        val e = key(code, down, device)
        if (controls.panelKey(e)) return
        if (controls.padKeyboardKey(e)) return
        controls.onKey(e)
    }

    private fun tap(code: Int) { press(code, true); press(code, false) }

    /** As GameActivity.dispatchGenericMotionEvent hands motion over outside a menu. */
    private fun move(e: MotionEvent) {
        if (controls.padKeyboardMotion(e)) return
        controls.onGeneric(e)
    }

    private fun waitOut() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PanelChord.WINDOW_MS + 50))

    private fun openPadKeyboard() {
        sink.grabbing = false
        tap(KeyEvent.KEYCODE_BUTTON_THUMBR)
        assertTrue(controls.padKeyboardOpen)
    }

    @Test fun r3ReleasedOnAScreenOpensTheControllerKeyboard() {
        openPadKeyboard()
    }

    @Test fun r3PressedInTheWorldLetsGoOnAScreenInsteadOfOpeningTheKeyboard() {
        press(KeyEvent.KEYCODE_BUTTON_THUMBR, true)
        sink.grabbing = false
        press(KeyEvent.KEYCODE_BUTTON_THUMBR, false)
        assertEquals(listOf("key ${K.GLFW_KEY_F5} down", "key ${K.GLFW_KEY_F5} up"), sink.take())
        assertFalse(controls.padKeyboardOpen)
    }

    @Test fun aDualSenseTriggerSentAsButtonAndAxisTurnsTheKeyboardPageOnce() {
        openPadKeyboard()
        press(KeyEvent.KEYCODE_BUTTON_L2, true)
        move(motion(7, MotionEvent.AXIS_LTRIGGER to 1f))
        move(motion(7, MotionEvent.AXIS_LTRIGGER to 0.4f))
        press(KeyEvent.KEYCODE_BUTTON_L2, false)
        move(motion(7, MotionEvent.AXIS_LTRIGGER to 0.1f))
        assertEquals(listOf("LT down", "LT up"), keyboardKeys)
    }

    @Test fun selectWithStartTogglesThePanelWhileTheKeyboardIsOpen() {
        openPadKeyboard()
        press(KeyEvent.KEYCODE_BUTTON_SELECT, true)
        press(KeyEvent.KEYCODE_BUTTON_START, true)
        press(KeyEvent.KEYCODE_BUTTON_START, false)
        press(KeyEvent.KEYCODE_BUTTON_SELECT, false)
        waitOut()
        assertEquals(1, panelOpens)
        assertTrue(controls.panelOpen)
        assertFalse(controls.padKeyboardOpen)
        assertEquals(emptyList<String>(), keyboardKeys)
    }

    @Test fun startAloneStillReachesTheKeyboardOnceTheWindowPasses() {
        openPadKeyboard()
        tap(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(emptyList<String>(), keyboardKeys)
        waitOut()
        assertEquals(listOf("Start down", "Start up"), keyboardKeys)
    }

    @Test fun aWaitingStartGoesBeforeTheNextButton() {
        openPadKeyboard()
        press(KeyEvent.KEYCODE_BUTTON_START, true)
        press(KeyEvent.KEYCODE_BUTTON_A, true)
        assertEquals(listOf("Start down", "A down"), keyboardKeys)
    }

    @Test fun aControllerThatGoesAwayLetsGoOfEverything() {
        move(motion(7, MotionEvent.AXIS_Y to -1f, MotionEvent.AXIS_RTRIGGER to 1f))
        press(KeyEvent.KEYCODE_BUTTON_B, true)
        assertEquals(setOf("key ${K.GLFW_KEY_W} down", "mouse 0 down", "key ${K.GLFW_KEY_LEFT_SHIFT} down"), sink.take().toSet())
        controls.forgetDevice(7)
        assertEquals(setOf("key ${K.GLFW_KEY_W} up", "mouse 0 up", "key ${K.GLFW_KEY_LEFT_SHIFT} up"), sink.take().toSet())
    }

    @Test fun anotherDeviceChangingLetsNothingGo() {
        move(motion(7, MotionEvent.AXIS_Y to -1f))
        sink.take()
        controls.forgetDevice(3)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun aCancelledJoystickStreamLetsGoOfItsSticks() {
        move(motion(7, MotionEvent.AXIS_Y to -1f))
        sink.take()
        move(motion(7, action = MotionEvent.ACTION_CANCEL))
        assertEquals(listOf("key ${K.GLFW_KEY_W} up"), sink.take())
    }

    @Test fun losingWindowFocusLetsGoOfHeldButtons() {
        press(KeyEvent.KEYCODE_BUTTON_A, true)
        move(motion(7, MotionEvent.AXIS_X to 1f))
        sink.take()
        controls.onWindowFocusChanged(false)
        assertEquals(setOf("key ${K.GLFW_KEY_SPACE} up", "key ${K.GLFW_KEY_D} up"), sink.take().toSet())
    }

    @Test fun anIdleSecondControllerDoesNotStopTheOneInUse() {
        move(motion(7, MotionEvent.AXIS_Y to -1f))
        sink.take()
        move(motion(8, MotionEvent.AXIS_Y to 0.03f))
        assertEquals(emptyList<String>(), sink.take())
        move(motion(8, MotionEvent.AXIS_X to 1f))
        assertEquals(listOf("key ${K.GLFW_KEY_W} up", "key ${K.GLFW_KEY_D} down"), sink.take())
        move(motion(7, MotionEvent.AXIS_Y to 0f))
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun stickNoiseLeavesTheTouchControlsShown() {
        move(motion(7, MotionEvent.AXIS_X to 0.04f, MotionEvent.AXIS_Z to -0.05f))
        assertEquals(View.VISIBLE, controls.view.visibility)
        move(motion(7, MotionEvent.AXIS_X to 0.8f))
        assertEquals(View.INVISIBLE, controls.view.visibility)
    }

    @Test fun aGenericPadsTriggersRestingAtMinusOneDoNothing() {
        move(motion(7, MotionEvent.AXIS_LTRIGGER to 0f, MotionEvent.AXIS_RTRIGGER to 0f))
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun theSideMenuKeepsStartAndSelectFromTheGameAndFocusesItsFirstRow() {
        controls.showSideMenu()
        assertTrue(controls.paused)
        tap(KeyEvent.KEYCODE_BUTTON_START)
        waitOut()
        assertEquals(emptyList<String>(), sink.take())
        activity.window.decorView.rootView.let { root ->
            val rows = ArrayList<View>()
            fun walk(v: View) {
                if (v.hasOnClickListeners() && v.parent !== controls) rows += v
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
            assertTrue(rows.isNotEmpty())
            assertTrue("every menu row can take focus", rows.all { it.isFocusable })
        }
    }

    @Test fun openingTheSideMenuLetsGoOfHeldKeyboardKeys() {
        controls.keyboardKeySent(K.GLFW_KEY_W.toInt(), true)
        controls.keyboardKeySent(K.GLFW_KEY_A.toInt(), true)
        controls.keyboardKeySent(K.GLFW_KEY_A.toInt(), false)
        controls.showSideMenu()
        assertEquals(listOf("key ${K.GLFW_KEY_W} up"), sink.take().filter { it.startsWith("key") })
        controls.back()
        assertEquals(emptyList<String>(), sink.take().filter { it.startsWith("key ${K.GLFW_KEY_W}") })
    }
}
