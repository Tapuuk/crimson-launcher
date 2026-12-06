package com.phonelauncher.app.ui.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class PadWatcherTest {
    private val calls = mutableListOf<String>()
    private val base = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Window.Callback::class.java)) { _, m, _ ->
        calls += m.name
        if (m.returnType == java.lang.Boolean.TYPE) false else null
    } as Window.Callback
    private val live = PadLive()
    private val watcher = Watcher(base, live)
    private val seen = mutableListOf<Int>()
    private val pad = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK

    init {
        live.intercept = { seen += it.keyCode; true }
    }

    private fun key(code: Int, action: Int, source: Int, scan: Int = 0, flags: Int = 0) =
        KeyEvent(0, 0, action, code, 0, 0, 3, scan, flags, source)

    @Test
    fun stickMadeDpadKeysReachThePageOnly() {
        watcher.dispatchKeyEvent(key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, InputDevice.SOURCE_JOYSTICK, flags = KeyEvent.FLAG_FALLBACK))
        watcher.dispatchKeyEvent(key(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN, InputDevice.SOURCE_JOYSTICK))
        assertEquals(emptyList<Int>(), seen)
        assertEquals(emptyList<Int>(), live.pressed)
        assertEquals(listOf("dispatchKeyEvent", "dispatchKeyEvent"), calls)
    }

    @Test
    fun realDpadKeysAreSeenAndShown() {
        assertTrue(watcher.dispatchKeyEvent(key(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN, pad or InputDevice.SOURCE_DPAD, scan = 103)))
        assertEquals(listOf(KeyEvent.KEYCODE_DPAD_UP), seen)
        assertEquals(listOf(KeyEvent.KEYCODE_DPAD_UP), live.pressed)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun losingFocusClearsHeldButtons() {
        watcher.dispatchKeyEvent(key(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, pad, scan = 304))
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_A), live.pressed)
        watcher.onWindowFocusChanged(false)
        assertEquals(emptyList<Int>(), live.pressed)
        assertEquals(listOf("onWindowFocusChanged"), calls)
    }

    @Test
    fun aDetachedWatcherOnlyPassesEventsOn() {
        unlink(watcher, watcher)
        watcher.dispatchKeyEvent(key(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, pad, scan = 304))
        assertEquals(emptyList<Int>(), seen)
        assertEquals(listOf("dispatchKeyEvent"), calls)
    }
}
