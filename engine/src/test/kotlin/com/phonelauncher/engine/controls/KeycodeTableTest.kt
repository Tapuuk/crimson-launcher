package com.phonelauncher.engine.controls

import android.view.KeyEvent
import net.kdt.pojavlaunch.EfficientAndroidLWJGLKeycode
import net.kdt.pojavlaunch.LwjglGlfwKeycode as K
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeycodeTableTest {
    private fun glfw(android: Int): Int {
        val i = EfficientAndroidLWJGLKeycode.getIndexByKey(android)
        return if (EfficientAndroidLWJGLKeycode.containsIndex(i)) EfficientAndroidLWJGLKeycode.getValueByIndex(i).toInt() else -1
    }

    @Test fun desktopKeysReachTheGame() {
        assertEquals(K.GLFW_KEY_DELETE.toInt(), glfw(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals(K.GLFW_KEY_LEFT_SUPER.toInt(), glfw(KeyEvent.KEYCODE_META_LEFT))
        assertEquals(K.GLFW_KEY_RIGHT_SUPER.toInt(), glfw(KeyEvent.KEYCODE_META_RIGHT))
        assertEquals(K.GLFW_KEY_SCROLL_LOCK.toInt(), glfw(KeyEvent.KEYCODE_SCROLL_LOCK))
        assertEquals(K.GLFW_KEY_PRINT_SCREEN.toInt(), glfw(KeyEvent.KEYCODE_SYSRQ))
        assertEquals(K.GLFW_KEY_MENU.toInt(), glfw(KeyEvent.KEYCODE_MENU))
    }

    @Test fun theTableStaysSortedSoEveryKeyIsFound() {
        val keys = listOf(
            KeyEvent.KEYCODE_UNKNOWN to K.GLFW_KEY_UNKNOWN, KeyEvent.KEYCODE_HOME to K.GLFW_KEY_HOME,
            KeyEvent.KEYCODE_0 to K.GLFW_KEY_0, KeyEvent.KEYCODE_A to K.GLFW_KEY_A, KeyEvent.KEYCODE_Z to K.GLFW_KEY_Z,
            KeyEvent.KEYCODE_ENTER to K.GLFW_KEY_ENTER, KeyEvent.KEYCODE_DEL to K.GLFW_KEY_BACKSPACE,
            KeyEvent.KEYCODE_PLUS to K.GLFW_KEY_KP_ADD, KeyEvent.KEYCODE_PAGE_UP to K.GLFW_KEY_PAGE_UP,
            KeyEvent.KEYCODE_ESCAPE to K.GLFW_KEY_ESCAPE, KeyEvent.KEYCODE_CTRL_LEFT to K.GLFW_KEY_LEFT_CONTROL,
            KeyEvent.KEYCODE_CAPS_LOCK to K.GLFW_KEY_CAPS_LOCK, KeyEvent.KEYCODE_BREAK to K.GLFW_KEY_PAUSE,
            KeyEvent.KEYCODE_INSERT to K.GLFW_KEY_INSERT, KeyEvent.KEYCODE_F1 to K.GLFW_KEY_F1,
            KeyEvent.KEYCODE_F12 to K.GLFW_KEY_F12, KeyEvent.KEYCODE_NUMPAD_0 to K.GLFW_KEY_KP_0,
            KeyEvent.KEYCODE_NUMPAD_EQUALS to K.GLFW_KEY_EQUAL,
        )
        for ((android, expected) in keys) assertEquals(KeyEvent.keyCodeToString(android), expected.toInt(), glfw(android))
    }
}
