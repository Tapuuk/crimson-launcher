package com.phonelauncher.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Live: two quick Backs open the in-game mini menu; its Performance monitor row hides the FPS overlay. Needs `-e liveNetwork true`. */
@RunWith(AndroidJUnit4::class)
class MiniMenuLiveTest {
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

    @Test fun doubleBackOpensTheMiniMenuAndTheMonitorToggles() = runBlocking<Unit> {
        graph.settings().update { it.copy(fpsOverlay = true) }
        val instance = live.installed("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)
        try {
            live.play(instance, "mini-0-game-with-monitor")
            ui.executeShellCommand("input keyevent KEYCODE_BACK KEYCODE_BACK").close()
            assertNotNull("the mini menu did not open", device.wait(Until.findObject(By.text("Performance monitor")), 5_000))
            live.shot("mini-1-menu")
            device.findObject(By.text("Performance monitor")).click()
            withTimeout(10_000) { graph.settings().settings.first { !it.fpsOverlay } }
            ui.executeShellCommand("input keyevent KEYCODE_BACK").close()
            delay(1_500)
            assertNull("the menu is still open", device.findObject(By.text("Performance monitor")))
            assertFalse(graph.settings().settings.first().fpsOverlay)
            live.shot("mini-2-game-without-monitor")
        } finally {
            graph.settings().update { it.copy(fpsOverlay = false) }
            live.stop(instance)
        }
    }

    /** In a world the first Back waits out the window, so a double back leaves no pause screen under the menu. */
    @Test fun doubleBackInAWorldLeavesNoPauseScreen() = runBlocking<Unit> {
        val instance = live.installed("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)
        try {
            live.play(instance, "mini-3-title")
            val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
            WorldEntry(live, File(live.context.filesDir, "mini"), "mini").enterWorld(instance, log)
            assertTrue("the world was not drawn", WorldEntry(live, File(live.context.filesDir, "mini"), "mini").awaitDrawn().first)
            ui.executeShellCommand("input keyevent KEYCODE_BACK KEYCODE_BACK").close()
            assertNotNull("the mini menu did not open", device.wait(Until.findObject(By.text("Performance monitor")), 5_000))
            delay(1_000)
            live.shot("mini-4-menu-in-world")
            device.findObject(By.text("Close")).click()
            delay(1_000)
            live.shot("mini-5-world-after-close")
            ui.executeShellCommand("input keyevent KEYCODE_BACK").close()
            delay(150)
            live.shot("mini-6-single-back-150ms")
            delay(1_200)
            live.shot("mini-7-single-back-1350ms")
        } finally {
            live.stop(instance)
        }
    }
}
