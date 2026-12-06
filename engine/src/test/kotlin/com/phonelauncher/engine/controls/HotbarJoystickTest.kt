package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HotbarJoystickTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun guiScaleMatchesMinecraft() {
        assertEquals(4, Hotbar.guiScale(0, 1920, 1080))
        assertEquals(2, Hotbar.guiScale(2, 1920, 1080))
        assertEquals(4, Hotbar.guiScale(0, 2400, 1080))
        assertEquals(2, Hotbar.guiScale(0, 1280, 600))
        assertEquals(1, Hotbar.guiScale(0, 600, 400))
    }

    @Test fun tapsOnTheHotbarPickSlots() {
        // 1920x1080 at scale 4: the hotbar spans x 596..1324, y 992..1080, slots 80 px wide.
        assertEquals(0, Hotbar.slotAt(600f, 1050f, 1920, 1080, 4))
        assertEquals(4, Hotbar.slotAt(960f, 1050f, 1920, 1080, 4))
        assertEquals(8, Hotbar.slotAt(1320f, 1050f, 1920, 1080, 4))
        assertNull(Hotbar.slotAt(960f, 900f, 1920, 1080, 4))
        assertNull(Hotbar.slotAt(500f, 1050f, 1920, 1080, 4))
    }

    @Test fun guiScaleIsReadFromOptions() {
        assertEquals(0, Hotbar.readGuiScale(tmp.root))
        File(tmp.root, "options.txt").writeText("version:4189\nguiScale:3\nfov:0.0\n")
        assertEquals(3, Hotbar.readGuiScale(tmp.root))
    }

    @Test fun joystickWalksInEightDirections() {
        val w = K.GLFW_KEY_W.toInt(); val a = K.GLFW_KEY_A.toInt(); val s = K.GLFW_KEY_S.toInt(); val d = K.GLFW_KEY_D.toInt()
        assertEquals(emptySet<Int>(), Joystick.keys(0.1f, -0.1f))
        assertEquals(setOf(w), Joystick.keys(0f, -0.8f))
        assertEquals(setOf(s), Joystick.keys(0f, 0.8f))
        assertEquals(setOf(a), Joystick.keys(-0.8f, 0.05f))
        assertEquals(setOf(w, d), Joystick.keys(0.6f, -0.6f))
        assertEquals(setOf(s, a), Joystick.keys(-0.6f, 0.6f))
    }

    @Test fun pushingForwardPastTheEdgeArmsTheLock() {
        assertFalse(Joystick.pastEdge(0f, -0.9f))
        assertTrue(Joystick.pastEdge(0f, -1.3f))
        assertTrue(Joystick.pastEdge(0.3f, -1.3f))
        assertFalse(Joystick.pastEdge(1.3f, -1.3f))
        assertFalse(Joystick.pastEdge(0f, 1.5f))
    }
}
