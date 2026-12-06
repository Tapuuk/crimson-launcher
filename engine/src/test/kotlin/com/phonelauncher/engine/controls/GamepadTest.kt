package com.phonelauncher.engine.controls

import android.view.KeyEvent
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadTest {
    private val sink = FakeSink()
    private val pad = Gamepad(sink, cursorSpeed = 10f)

    @Test fun buttonsPlayAsKeysInTheWorld() {
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, false)
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_R1, true)
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE} down", "key ${K.GLFW_KEY_SPACE} up", "key ${K.GLFW_KEY_E} down", "scroll -1"), sink.take())
    }

    @Test fun aReleaseSendsWhatThePressSentAfterAScreenOpens() {
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true)
        sink.grabbing = false
        pad.button(KeyEvent.KEYCODE_BUTTON_A, false)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true)
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE} down", "key ${K.GLFW_KEY_SPACE} up", "mouse 0 down"), sink.take())
    }

    @Test fun leftStickWalksAndTriggersBreakAndUse() {
        pad.axes(0f, -0.9f, 0f, 0f, 0f, 0f, 0f, 0f)
        pad.axes(0.8f, -0.9f, 0f, 0f, 0f, 0.9f, 0f, 0f)
        pad.axes(0f, 0f, 0f, 0f, 0.9f, 0f, 0f, 0f)
        assertEquals(
            listOf(
                "key ${K.GLFW_KEY_W} down",
                "key ${K.GLFW_KEY_D} down", "mouse 0 down",
                "key ${K.GLFW_KEY_W} up", "key ${K.GLFW_KEY_D} up", "mouse 1 down", "mouse 0 up",
            ),
            sink.take(),
        )
    }

    @Test fun rightStickTurnsTheCameraEachFrame() {
        pad.axes(0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f)
        assertTrue(pad.moving)
        pad.frame(16f)
        assertEquals(listOf("by 10,0"), sink.take())
    }

    @Test fun onAScreenTheStickMovesTheCursor() {
        sink.grabbing = false
        pad.axes(-1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertTrue(pad.moving)
        pad.frame(32f)
        assertEquals(listOf("by -20,0"), sink.take())
    }

    @Test fun releaseLetsGoOfEverything() {
        pad.button(KeyEvent.KEYCODE_BUTTON_B, true)
        pad.axes(0f, -1f, 0f, 0f, 0f, 1f, 0f, 0f)
        sink.take()
        pad.release()
        assertEquals(setOf("key ${K.GLFW_KEY_W} up", "key ${K.GLFW_KEY_LEFT_SHIFT} up", "mouse 0 up"), sink.take().toSet())
    }

    @Test fun inTheWorldTheButtonsThatDifferFromBedrocksLayoutMatchIt() {
        assertEquals(K.GLFW_KEY_F.toInt(), Gamepad.worldButton(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(K.GLFW_KEY_T.toInt(), Gamepad.worldButton(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(K.GLFW_KEY_TAB.toInt(), Gamepad.worldButton(KeyEvent.KEYCODE_BUTTON_SELECT))
        assertEquals(K.GLFW_KEY_Q.toInt(), Gamepad.worldButton(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(K.GLFW_KEY_F5.toInt(), Gamepad.worldButton(KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test fun selectHoldsThePlayerListOpenUntilReleased() {
        pad.button(KeyEvent.KEYCODE_BUTTON_SELECT, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_SELECT, false)
        assertEquals(listOf("key ${K.GLFW_KEY_TAB} down", "key ${K.GLFW_KEY_TAB} up"), sink.take())
    }

    @Test fun lookSpeedScalesOnlyTheCamera() {
        pad.settings = PadSettings(lookSpeed = 2f)
        pad.axes(0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        sink.grabbing = false
        pad.axes(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        assertEquals(listOf("by 20,0", "by 10,0"), sink.take())
    }

    @Test fun invertYFlipsTheCameraButNotTheCursor() {
        pad.settings = PadSettings(invertY = true)
        pad.axes(0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        sink.grabbing = false
        pad.axes(0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        assertEquals(listOf("by 0,-10", "by 0,10"), sink.take())
    }

    @Test fun swappedSticksWalkWithTheRightAndTurnWithTheLeft() {
        pad.settings = PadSettings(swapSticks = true)
        pad.axes(1f, 0f, 0f, -0.9f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        assertEquals(listOf("key ${K.GLFW_KEY_W} down", "by 10,0"), sink.take())
    }

    @Test fun eachStickHasItsOwnDeadZone() {
        pad.settings = PadSettings(leftDeadzone = 0.5f, rightDeadzone = 2f)
        pad.axes(0f, -0.3f, 0.25f, 0f, 0f, 0f, 0f, 0f)
        assertTrue("the right stick is inside its larger dead zone", !pad.moving)
        pad.frame(16f)
        assertEquals(listOf("key ${K.GLFW_KEY_W} down"), sink.take())
        pad.axes(0f, -0.3f, 0.65f, 0f, 0f, 0f, 0f, 0f)
        pad.frame(16f)
        assertEquals(listOf("by 2,0"), sink.take())
    }

    @Test fun menuButtonsFollowTheMenuMapAndWorldButtonsTheWorldMap() {
        pad.settings = PadSettings(menuMap = mapOf(KeyEvent.KEYCODE_BUTTON_Y to K.GLFW_KEY_Q.toInt()))
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, false)
        sink.grabbing = false
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, true)
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, false)
        assertEquals(
            listOf("key ${K.GLFW_KEY_E} down", "key ${K.GLFW_KEY_E} up", "key ${K.GLFW_KEY_Q} down", "key ${K.GLFW_KEY_Q} up"),
            sink.take(),
        )
    }

    @Test fun theDeadZoneIsRoundAndTheStickStartsFromZeroJustOutsideIt() {
        assertNull(Gamepad.radial(0.1f, 0.1f, 0.15f))
        val (x, y) = Gamepad.radial(0.16f, 0f, 0.15f)!!
        assertTrue("no jump at the edge of the zone", x in 0f..0.001f)
        assertEquals(0f, y, 0f)
        val (dx, dy) = Gamepad.radial(0.6f, 0.6f, 0.15f)!!
        assertEquals(dx, dy, 1e-6f)
        val (fx, _) = Gamepad.radial(1f, 0f, 0.15f)!!
        assertEquals(1f, fx, 1e-6f)
        val (big, _) = Gamepad.radial(0.31f, 0f, 0.3f)!!
        assertTrue("a doubled dead zone starts from zero too", big < 0.001f)
    }

    @Test fun aSmallDiagonalTurnsTheCameraOnBothAxesAlike() {
        pad.axes(0f, 0f, 0.7f, 0.7f, 0f, 0f, 0f, 0f)
        pad.frame(160f)
        val (x, y) = sink.take().single().removePrefix("by ").split(",").map(String::toInt)
        assertEquals(x, y)
        assertTrue(x > 0)
    }

    @Test fun anAnalogTriggerPressesPastHalfAndLetsGoUnderAThird() {
        pad.axes(0f, 0f, 0f, 0f, 0f, 0.45f, 0f, 0f)
        assertEquals(emptyList<String>(), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0f, 0.55f, 0f, 0f)
        assertEquals(listOf("mouse 0 down"), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0f, 0.35f, 0f, 0f)
        assertEquals(emptyList<String>(), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0f, 0.25f, 0f, 0f)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun aTriggerSentAsButtonAndAxisActsOnce() {
        pad.button(KeyEvent.KEYCODE_BUTTON_R2, true)
        pad.axes(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f)
        pad.button(KeyEvent.KEYCODE_BUTTON_R2, false)
        assertEquals(listOf("mouse 0 down"), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0f, 0.2f, 0f, 0f)
        assertEquals(listOf("mouse 0 up"), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0.9f, 0f, 0f, 0f)
        pad.button(KeyEvent.KEYCODE_BUTTON_L2, true)
        pad.axes(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(listOf("mouse 1 down"), sink.take())
        pad.button(KeyEvent.KEYCODE_BUTTON_L2, false)
        assertEquals(listOf("mouse 1 up"), sink.take())
    }

    @Test fun releaseResetsTheTriggersSoTheNextPullPressesAgain() {
        pad.axes(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f)
        pad.release()
        sink.take()
        pad.axes(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f)
        assertEquals(listOf("mouse 0 down"), sink.take())
    }

    @Test fun extraButtonsCanBeRemappedAndHaveNames() {
        pad.settings = PadSettings(worldMap = mapOf(KeyEvent.KEYCODE_BUTTON_1 to K.GLFW_KEY_Q.toInt(), KeyEvent.KEYCODE_MEDIA_RECORD to K.GLFW_KEY_F2.toInt()))
        assertTrue(pad.button(KeyEvent.KEYCODE_BUTTON_1, true))
        assertTrue(pad.button(KeyEvent.KEYCODE_BUTTON_1, false))
        assertTrue(pad.button(KeyEvent.KEYCODE_MEDIA_RECORD, true))
        assertTrue(pad.button(KeyEvent.KEYCODE_MEDIA_RECORD, false))
        assertEquals(listOf("key ${K.GLFW_KEY_Q} down", "key ${K.GLFW_KEY_Q} up", "key ${K.GLFW_KEY_F2} down", "key ${K.GLFW_KEY_F2} up"), sink.take())
        pad.settings = PadSettings()
        assertTrue("an unmapped controller button stops here", pad.button(KeyEvent.KEYCODE_BUTTON_C, true))
        assertFalse("an unmapped Share button goes on to the system", pad.button(KeyEvent.KEYCODE_MEDIA_RECORD, true))
        assertEquals("Button 1", Gamepad.buttonName(KeyEvent.KEYCODE_BUTTON_1))
        assertEquals("Button 16", Gamepad.buttonName(KeyEvent.KEYCODE_BUTTON_16))
        assertEquals("C", Gamepad.buttonName(KeyEvent.KEYCODE_BUTTON_C))
        assertEquals("Z", Gamepad.buttonName(KeyEvent.KEYCODE_BUTTON_Z))
        assertEquals("Share", Gamepad.buttonName(KeyEvent.KEYCODE_MEDIA_RECORD))
        assertTrue(Gamepad.canRemap(KeyEvent.KEYCODE_BUTTON_12))
        assertTrue(Gamepad.canRemap(KeyEvent.KEYCODE_DPAD_UP))
        assertFalse(Gamepad.canRemap(KeyEvent.KEYCODE_W))
        assertEquals(19, Gamepad.extraButtons.size)
    }

    @Test fun walkingKeysLetGoWhenAScreenOpensAndComeBackInTheWorld() {
        pad.axes(0f, -1f, 0f, 0f, 0f, 0f, 0f, 0f)
        sink.take()
        sink.grabbing = false
        pad.onGrabChanged()
        assertEquals(listOf("key ${K.GLFW_KEY_W} up"), sink.take())
        assertTrue("the stick now moves the cursor", pad.moving)
        sink.grabbing = true
        pad.onGrabChanged()
        assertEquals(listOf("key ${K.GLFW_KEY_W} down"), sink.take())
    }

    @Test fun onAScreenTheRightStickOnlyScrolls() {
        sink.grabbing = false
        pad.axes(0f, 0f, 0.9f, -1f, 0f, 0f, 0f, 0f)
        pad.frame(120f)
        assertEquals(listOf("scroll 1"), sink.take())
        pad.frame(60f)
        assertEquals(emptyList<String>(), sink.take())
        pad.axes(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        pad.axes(0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f)
        pad.frame(60f)
        assertEquals("the half step left from before is gone", emptyList<String>(), sink.take())
        pad.frame(60f)
        assertEquals(listOf("scroll 1"), sink.take())
    }

    @Test fun idleNoiseIsNotUseButASmallPushOrTriggerOrHatIs() {
        assertFalse(pad.engaged(PadAxes.State(lx = 0.05f, ly = -0.08f, rx = 0.1f)))
        assertTrue(pad.engaged(PadAxes.State(lx = 0.3f)))
        assertTrue(pad.engaged(PadAxes.State(rt = 0.4f)))
        assertTrue(pad.engaged(PadAxes.State(hatY = 1f)))
        assertFalse(pad.axes(PadAxes.State(lx = 0.05f)))
        assertTrue(pad.axes(PadAxes.State(hatX = -1f)))
        assertTrue(pad.holds(KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(pad.axes(PadAxes.State(hatX = -1f)))
        assertTrue(pad.axes(PadAxes.State()))
    }

    @Test fun twoControllersHoldingTheSameButtonLetGoOnlyWhenBothDo() {
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true, device = 1)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, true, device = 2)
        pad.button(KeyEvent.KEYCODE_BUTTON_A, false, device = 1)
        assertTrue(pad.holds(KeyEvent.KEYCODE_BUTTON_A, 2))
        assertFalse(pad.holds(KeyEvent.KEYCODE_BUTTON_A, 1))
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE} down"), sink.take())
        pad.button(KeyEvent.KEYCODE_BUTTON_A, false, device = 2)
        assertEquals(listOf("key ${K.GLFW_KEY_SPACE} up"), sink.take())
    }

    @Test fun aSecondControllerKeepsItsOwnHoldWhenTheFirstLetsGo() {
        pad.button(KeyEvent.KEYCODE_BUTTON_B, true, device = 1)
        pad.button(KeyEvent.KEYCODE_BUTTON_Y, true, device = 2)
        pad.button(KeyEvent.KEYCODE_BUTTON_B, false, device = 1)
        assertEquals(listOf("key ${K.GLFW_KEY_LEFT_SHIFT} down", "key ${K.GLFW_KEY_E} down", "key ${K.GLFW_KEY_LEFT_SHIFT} up"), sink.take())
        assertTrue(pad.holds(KeyEvent.KEYCODE_BUTTON_Y, 2))
    }
}
