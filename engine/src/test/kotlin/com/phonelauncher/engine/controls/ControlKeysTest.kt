package com.phonelauncher.engine.controls

import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlKeysTest {
    @Test fun keysAndMouseActionsReachTheGame() {
        val sink = FakeSink()
        assertTrue(ControlKeys.send(sink, K.GLFW_KEY_SPACE.toInt(), true))
        assertTrue(ControlKeys.send(sink, K.GLFW_KEY_SPACE.toInt(), false))
        ControlKeys.send(sink, ControlKeys.MOUSE_LEFT, true)
        ControlKeys.send(sink, ControlKeys.MOUSE_RIGHT, true)
        ControlKeys.send(sink, ControlKeys.MOUSE_MIDDLE, false)
        ControlKeys.send(sink, ControlKeys.SCROLL_UP, true)
        ControlKeys.send(sink, ControlKeys.SCROLL_UP, false)
        ControlKeys.send(sink, ControlKeys.SCROLL_DOWN, true)
        assertEquals(
            listOf("key 32 down", "key 32 up", "mouse 0 down", "mouse 1 down", "mouse 2 up", "scroll -1"),
            sink.take(),
        )
    }

    @Test fun keyboardAndMenuAreLeftToTheOverlay() {
        val sink = FakeSink()
        assertFalse(ControlKeys.send(sink, ControlKeys.KEYBOARD, true))
        assertFalse(ControlKeys.send(sink, ControlKeys.MENU, true))
        assertFalse(ControlKeys.send(sink, ControlKeys.NONE, true))
        assertTrue(sink.events.isEmpty())
    }

    @Test fun pojavSpecialCodesKeepTheirValues() {
        assertEquals(-1, ControlKeys.KEYBOARD)
        assertEquals(-3, ControlKeys.MOUSE_LEFT)
        assertEquals(-4, ControlKeys.MOUSE_RIGHT)
        assertEquals(-6, ControlKeys.MOUSE_MIDDLE)
        assertEquals(-7, ControlKeys.SCROLL_UP)
        assertEquals(-8, ControlKeys.SCROLL_DOWN)
        assertEquals(-9, ControlKeys.MENU)
        assertEquals(-2, ControlKeys.HIDE_CONTROLS)
        assertEquals(-5, ControlKeys.VIRTUAL_MOUSE)
    }

    @Test fun scrollFiresOnReleaseLikePojav() {
        val sink = FakeSink()
        ControlKeys.send(sink, ControlKeys.SCROLL_UP, true)
        assertTrue(sink.take().isEmpty())
        ControlKeys.send(sink, ControlKeys.SCROLL_UP, false)
        ControlKeys.send(sink, ControlKeys.SCROLL_DOWN, true)
        ControlKeys.send(sink, ControlKeys.SCROLL_DOWN, false)
        assertEquals(listOf("scroll -1", "scroll 1"), sink.take())
    }

    @Test fun everyKeyboardKeyAndMouseButtonCanBeChosen() {
        val codes = ControlKeys.choices.map { it.code }.toSet()
        val glfw = (32..96) + (256..269) + (280..284) + (290..314) + (320..336) + (340..348)
        val defined = glfw.filter { runCatching { K::class.java.fields.any { f -> f.name.startsWith("GLFW_KEY_") && f.getShort(null).toInt() == it } }.getOrDefault(false) }
        assertTrue(defined.filter { it !in codes }.toString(), defined.all { it in codes })
        for (c in listOf(ControlKeys.MOUSE_LEFT, ControlKeys.MOUSE_RIGHT, ControlKeys.MOUSE_MIDDLE, ControlKeys.MOUSE_BACK, ControlKeys.MOUSE_FORWARD, ControlKeys.SCROLL_UP, ControlKeys.SCROLL_DOWN, ControlKeys.HIDE_CONTROLS, ControlKeys.VIRTUAL_MOUSE)) {
            assertTrue("$c", c in codes)
        }
    }

    @Test fun everyChoiceIsListedOnce() {
        val codes = ControlKeys.choices.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(K.GLFW_KEY_W.toInt() in codes)
        assertTrue(K.GLFW_KEY_9.toInt() in codes)
        assertTrue(K.GLFW_KEY_F12.toInt() in codes)
    }

    @Test fun minecraftKeysGetTheirIcons() {
        assertEquals(ControlKeys.Icon.JUMP, ControlKeys.icon(listOf(K.GLFW_KEY_SPACE.toInt())))
        assertEquals(ControlKeys.Icon.INVENTORY, ControlKeys.icon(listOf(K.GLFW_KEY_E.toInt())))
        assertEquals(ControlKeys.Icon.MENU, ControlKeys.icon(listOf(ControlKeys.MENU)))
        assertEquals(null, ControlKeys.icon(listOf(K.GLFW_KEY_G.toInt())))
        assertEquals("G", ControlKeys.shortLabel(listOf(K.GLFW_KEY_G.toInt())))
        assertEquals("Ctrl+C", ControlKeys.shortLabel(listOf(K.GLFW_KEY_LEFT_CONTROL.toInt(), K.GLFW_KEY_C.toInt())))
    }
}
