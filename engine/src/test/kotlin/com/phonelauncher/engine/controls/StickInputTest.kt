package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StickInputTest {
    private val sink = FakeSink()
    private val stick = StickInput(sink)
    private val w = "key ${K.GLFW_KEY_W.toInt()}"
    private val d = "key ${K.GLFW_KEY_D.toInt()}"

    @Test fun theJoystickOnlyWalksHoweverFarItIsPushed() {
        stick.down()
        stick.move(0f, -0.8f, forwardLock = false)
        assertEquals(listOf("$w down"), sink.take())
        stick.move(0f, -1.5f, forwardLock = false)
        assertEquals(emptyList<String>(), sink.take())
        stick.up()
        assertEquals(listOf("$w up"), sink.take())
    }

    @Test fun lettingGoPastTheEdgeLocksForwardUntilTheNextTouch() {
        stick.down()
        stick.move(0.7f, -1.25f, forwardLock = true)
        assertEquals(setOf("$w down", "$d down"), sink.take().toSet())
        assertTrue(stick.armed)
        stick.up()
        assertEquals(listOf("$d up"), sink.take())
        assertTrue(stick.locked)

        stick.down()
        assertEquals(listOf("$w up"), sink.take())
        assertFalse(stick.locked)
        stick.up()
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun pullingBackBeforeLettingGoDoesNotLock() {
        stick.move(0f, -1.3f, forwardLock = true)
        stick.move(0f, -0.6f, forwardLock = true)
        assertFalse(stick.armed)
        sink.take()
        stick.up()
        assertEquals(listOf("$w up"), sink.take())
        assertFalse(stick.locked)
    }

    @Test fun cancellingOrClearingLetsGoOfEverything() {
        stick.move(0f, -1.3f, forwardLock = true)
        sink.take()
        stick.up(cancel = true)
        assertEquals(listOf("$w up"), sink.take())
        assertFalse(stick.locked)

        stick.move(0f, -1.3f, forwardLock = true)
        stick.up()
        sink.take()
        stick.clear()
        assertEquals(listOf("$w up"), sink.take())
        assertFalse(stick.locked)
    }
}
