package com.phonelauncher.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: chat opened with a controller in a world shows the controller keyboard, and what it types is sent to chat.
 * Needs `-e liveNetwork true`.
 */
@RunWith(AndroidJUnit4::class)
class PadKeyboardLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun chatTypedWithTheController() = runBlocking<Unit> {
        val instance = live.installed("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)
        try {
            live.play(instance, "padkb-0-title")
            val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
            val entry = WorldEntry(live, File(live.context.filesDir, "padkb"), "padkb")
            entry.enterWorld(instance, log)
            assertTrue("the world was not drawn", entry.awaitDrawn().first)
            delay(3_000)

            // D-pad right opens chat in the world.
            pad(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue("the controller keyboard did not open for chat", awaitKeyboard(true))
            live.shot("padkb-1-open")
            // From q: down to a, right to h, then up and right to i.
            pad(KeyEvent.KEYCODE_DPAD_DOWN)
            repeat(5) { pad(KeyEvent.KEYCODE_DPAD_RIGHT) }
            pad(KeyEvent.KEYCODE_BUTTON_A)
            pad(KeyEvent.KEYCODE_DPAD_UP)
            repeat(2) { pad(KeyEvent.KEYCODE_DPAD_RIGHT) }
            pad(KeyEvent.KEYCODE_BUTTON_A)
            pad(KeyEvent.KEYCODE_BUTTON_Y)
            pad(KeyEvent.KEYCODE_BUTTON_X)
            delay(500)
            live.shot("padkb-2-typed")
            pad(KeyEvent.KEYCODE_BUTTON_START)
            assertTrue("Menu did not close the keyboard", awaitKeyboard(false))
            val line = withTimeoutOrNull(10_000) {
                while (true) {
                    log.readLines().lastOrNull { "[CHAT]" in it && it.trimEnd().endsWith("> hi") }?.let { return@withTimeoutOrNull it }
                    delay(300)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            assertTrue("no chat line \"hi\" in the game log", line != null)
            live.shot("padkb-3-sent")
        } finally {
            live.stop(instance)
        }
    }

    private fun shown() = device.findObject(By.desc("Backspace")) != null

    private suspend fun awaitKeyboard(open: Boolean): Boolean = withTimeoutOrNull(8_000) {
        while (shown() != open) delay(200)
        true
    } ?: false

    private suspend fun pad(code: Int) {
        val t = SystemClock.uptimeMillis()
        assertTrue(ui.injectInputEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0, PAD, 0, 0, InputDevice.SOURCE_GAMEPAD), true))
        assertTrue(ui.injectInputEvent(KeyEvent(t, t + 50, KeyEvent.ACTION_UP, code, 0, 0, PAD, 0, 0, InputDevice.SOURCE_GAMEPAD), true))
        delay(150)
    }

    private companion object {
        const val PAD = 4721
    }
}
