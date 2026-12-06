package com.phonelauncher.app

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.controls.PadSettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: the controller panel over a running world. Guide toggles it, Select with Start toggles it on a pad without Guide,
 * the side menu's Controller row opens it, B and Back close it, the game gets no controller or keyboard input while it
 * is open, and Invert Y reaches the running game. The pause menu, read from the game's own F2 screenshot, tells whether
 * a Start press reached the game. Needs `-e liveNetwork true`.
 */
@RunWith(AndroidJUnit4::class)
class ControllerPanelLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val mark = System.currentTimeMillis()

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun panelOpensClosesAndHoldsTheGame() = runBlocking<Unit> {
        val pads = PadSettingsStore.inFiles(live.context.filesDir, null)
        val before = pads.global()
        pads.setGlobal(before.copy(invertY = false))
        val instance = live.installed("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)
        try {
            live.play(instance, "panel-0-title")
            val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
            val entry = WorldEntry(live, File(live.context.filesDir, "panel"), "panel")
            entry.enterWorld(instance, log)
            assertTrue("the world was not drawn", entry.awaitDrawn().first)
            delay(3_000)
            val shots = File(graph.paths().gameDir(instance.id), "screenshots")
            assertFalse("the world starts paused", pauseShown(shots))
            val oldShots = shots.list().orEmpty().toSet()
            Log.i(TAG, "start mark $mark")

            // Select and Start together on a pad without Guide. Android gives every injected event the virtual keyboard's
            // device id, so this runs before a Guide press marks that device as having one.
            chord(CHORD_PAD)
            assertTrue("Select and Start did not open the panel", awaitPanel(true))
            live.shot("panel-3-chord-open")
            chord(CHORD_PAD)
            assertTrue("Select and Start did not close the panel", awaitPanel(false))
            assertFalse("the chord's Start reached the game", pauseShown(shots))

            // Guide opens the panel; nothing sent while it is open reaches the game.
            pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
            assertTrue("Guide did not open the panel", awaitPanel(true))
            delay(500)
            live.shot("panel-1-guide-open")
            for (code in listOf(KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_SELECT)) {
                pad(code, GUIDE_PAD)
                delay(300)
                assertTrue("the panel closed on pad key $code", panelShown())
            }
            stick(0.9f, 0f)
            stick(0f, 0f)
            delay(300)
            assertTrue("the panel closed on the stick", panelShown())
            for (code in listOf(KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_F2)) {
                sh("input keyevent $code")
                delay(300)
                assertTrue("the panel closed on key $code", panelShown())
            }
            delay(1_200)
            assertEquals("F2 reached the game while the panel was open", emptyList<String>(), shots.list().orEmpty().filter { it !in oldShots })
            live.shot("panel-2-after-keys")
            pad(KeyEvent.KEYCODE_BUTTON_B, GUIDE_PAD)
            assertTrue("B did not close the panel", awaitPanel(false))
            assertFalse("Start reached the game while the panel was open", pauseShown(shots))

            // A keyboard's Escape stays with the panel.
            pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
            assertTrue(awaitPanel(true))
            sh("input keyevent ${KeyEvent.KEYCODE_ESCAPE}")
            delay(500)
            pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
            assertTrue("Guide did not close the panel", awaitPanel(false))
            assertFalse("Escape reached the game", pauseShown(shots))

            // Input reaches the game again once it is closed.
            pad(KeyEvent.KEYCODE_BUTTON_START, GUIDE_PAD)
            delay(1_000)
            assertTrue("Start did not reach the game after the panel closed", pauseShown(shots))
            pad(KeyEvent.KEYCODE_BUTTON_START, GUIDE_PAD)
            delay(1_000)
            assertFalse("the pause menu stayed", pauseShown(shots))

            // The side menu's Controller row; Back closes it.
            sh("input keyevent KEYCODE_BACK KEYCODE_BACK")
            assertNotNull("the side menu did not open", device.wait(Until.findObject(By.text("Performance monitor")), 5_000))
            live.shot("panel-4-side-menu")
            val row = device.findObject(By.text("Controller"))
                ?: device.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.text("Controller")))
            assertNotNull("no Controller row in the side menu", row)
            row!!.click()
            assertTrue("the Controller row did not open the panel", awaitPanel(true))
            delay(500)
            live.shot("panel-5-row-open")
            sh("input keyevent KEYCODE_BACK")
            assertTrue("Back did not close the panel", awaitPanel(false))

            // Invert Y changes the running game's controller settings.
            pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
            assertTrue(awaitPanel(true))
            val invert = device.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(By.text("Invert Y")))
                ?: device.findObject(By.text("Invert Y"))
            assertNotNull("no Invert Y row", invert)
            invert!!.click()
            assertNotNull("the game did not pick up Invert Y", withTimeoutOrNull(5_000) {
                while (true) { gameLog().firstOrNull { "invertY=true" in it }?.let { return@withTimeoutOrNull it }; delay(300) }
                @Suppress("UNREACHABLE_CODE") null
            })
            live.shot("panel-6-invert-on")
            pad(KeyEvent.KEYCODE_BUTTON_B, GUIDE_PAD)
            assertTrue(awaitPanel(false))

            // Open and close five times; the game keeps running.
            repeat(5) { i ->
                pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
                assertTrue("open $i", awaitPanel(true))
                pad(KeyEvent.KEYCODE_BUTTON_MODE, GUIDE_PAD)
                assertTrue("close $i", awaitPanel(false))
            }
            delay(2_000)
            assertTrue("the game ended: ${graph.launcher().state.value}", graph.launcher().state.value is LaunchState.Playing)
            val crashes = gameLog(all = true).filter { "FATAL EXCEPTION" in it || "E/AndroidRuntime" in it }
            assertTrue("crash lines: $crashes", crashes.isEmpty())
            live.shot("panel-7-after-cycles")
        } finally {
            pads.setGlobal(before)
            live.stop(instance)
        }
    }

    private fun panelShown() = device.findObject(By.text("Controller")) != null && device.findObject(By.text("Performance monitor")) == null

    private suspend fun awaitPanel(shown: Boolean): Boolean = withTimeoutOrNull(5_000) {
        while (panelShown() != shown) delay(200)
        true
    } ?: false

    private fun pad(code: Int, deviceId: Int) {
        val t = SystemClock.uptimeMillis()
        inject(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0, deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD))
        inject(KeyEvent(t, t + 50, KeyEvent.ACTION_UP, code, 0, 0, deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD))
    }

    private suspend fun chord(deviceId: Int) {
        val t = SystemClock.uptimeMillis()
        val src = InputDevice.SOURCE_GAMEPAD
        inject(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_SELECT, 0, 0, deviceId, 0, 0, src))
        inject(KeyEvent(t + 30, t + 30, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_START, 0, 0, deviceId, 0, 0, src))
        delay(100)
        val u = SystemClock.uptimeMillis()
        inject(KeyEvent(t, u, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT, 0, 0, deviceId, 0, 0, src))
        inject(KeyEvent(t + 30, u, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_START, 0, 0, deviceId, 0, 0, src))
    }

    private fun stick(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_UNKNOWN })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_X, x); setAxisValue(MotionEvent.AXIS_Y, y) })
        val e = MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, 1, props, coords, 0, 0, 1f, 1f, GUIDE_PAD, 0, InputDevice.SOURCE_JOYSTICK, 0)
        inject(e)
        e.recycle()
    }

    private fun inject(e: android.view.InputEvent) = assertTrue("injecting $e", ui.injectInputEvent(e, true))

    /** Whether the game shows its pause menu, from an F2 screenshot. */
    private suspend fun pauseShown(dir: File): Boolean {
        val old = dir.list().orEmpty().toSet()
        sh("input keyevent ${KeyEvent.KEYCODE_F2}")
        val file = withTimeout(30_000) {
            while (true) {
                val f = dir.listFiles().orEmpty().firstOrNull { it.name !in old && it.name.endsWith(".png") }
                if (f != null) { val n = f.length(); delay(400); if (n > 0 && f.length() == n) return@withTimeout f }
                delay(300)
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
        val buttons = MenuButtons.find(BitmapFactory.decodeFile(file.path)).size
        file.delete()
        Log.i(TAG, "F2 shot shows $buttons buttons")
        return buttons >= 4
    }

    /** The game process's PlControls lines since this test's start mark, or every crash line when [all]. */
    private fun gameLog(all: Boolean = false): List<String> {
        val out = sh(if (all) "logcat -d -v brief AndroidRuntime:E PlControls:I $TAG:I *:S" else "logcat -d -v brief PlControls:I $TAG:I *:S")
        return out.lines().dropWhile { "start mark $mark" !in it }
    }

    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    private companion object {
        const val TAG = "PanelLiveTest"
        const val GUIDE_PAD = 4711
        const val CHORD_PAD = 4712
    }
}
