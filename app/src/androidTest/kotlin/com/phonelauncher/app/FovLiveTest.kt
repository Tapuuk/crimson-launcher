package com.phonelauncher.app

import android.app.ActivityManager
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.gameoptions.GameOptionsFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: verifies that dragging the Game tab FOV slider and setting the global FOV default both
 * write `options.txt` and survive a real Minecraft launch on the emulator.
 */
@RunWith(AndroidJUnit4::class)
class FovLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val created = mutableListOf<String>()

    @Before
    fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        graph.settings().update { it.copy(firstRunDone = true, launchDefaults = LaunchDefaults()) }
        live.offlinePlayer()
    }

    @After
    fun cleanUp() {
        val am = live.context.getSystemService(ActivityManager::class.java)
        am.runningAppProcesses.orEmpty().filter { it.processName.endsWith(":game") }.forEach { android.os.Process.killProcess(it.pid) }
        runBlocking {
            graph.settings().update { it.copy(launchDefaults = LaunchDefaults()) }
            created.forEach { id -> graph.instances().get(id)?.let { graph.instances().delete(id) } }
        }
    }

    @Test
    fun gameTabFovSliderWritesAndSurvivesRealMinecraftLaunch() = runBlocking {
        val name = "FOV live 1.21.1"
        val instance = live.installed(name, "1.21.1", Loader.VANILLA, RendererId.MOBILEGLUES)
        created += instance.id
        val gameDir = graph.paths().gameDir(instance.id)
        val options = File(gameDir, "options.txt")

        live.context.startActivity(
            Intent(live.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        device.waitForIdle()
        PageSizeNotice.dismiss()
        device.wait(Until.findObject(By.text(name)), 20_000).also { assertNotNull("no $name tile", it) }.click()
        device.wait(Until.findObject(By.text("Game")), 20_000).also { assertNotNull("no Game tab", it) }.click()
        device.wait(Until.findObject(By.text("Battery")), 10_000).also { assertNotNull("Game tab did not open", it) }

        scrollToSlider("Field of view")
        val slider = device.findObject(By.desc("Field of view"))?.visibleBounds
            ?: error("no Field of view slider; visible=${visibleLabels()}")
        device.swipe(slider.centerX(), slider.centerY(), slider.right - 12, slider.centerY(), 20)

        var chosen = 70
        withTimeout(10_000) {
            while (true) {
                if (options.isFile) {
                    chosen = GameOptionsFile(gameDir).player("1.21.1").fovDegrees
                    if (chosen > 80) break
                }
                delay(200)
            }
        }
        Log.i(TAG, "slider chose FOV=$chosen, lines=${options.readLines().filter { it.startsWith("fov:") }}")
        live.shot("fov-live-slider")

        device.pressHome()
        live.play(instance, "fov-live-game-tab")
        live.stop(instance)

        val after = GameOptionsFile(gameDir).player("1.21.1").fovDegrees
        Log.i(TAG, "FOV after exit: chosen=$chosen actual=$after lines=${options.readLines().filter { it.startsWith("fov:") }}")
        assertEquals("Minecraft should preserve the slider FOV", chosen, after)
    }

    @Test
    fun globalDefaultFovAppliesToExistingUntouchedInstanceAtLaunch() = runBlocking {
        val instance = live.installed("FOV global 1.21.1", "1.21.1", Loader.VANILLA, RendererId.MOBILEGLUES)
        created += instance.id
        val gameDir = graph.paths().gameDir(instance.id).apply { mkdirs() }
        val options = File(gameDir, "options.txt")
        options.writeText("fov:0.0\n")

        graph.settings().update { it.copy(launchDefaults = LaunchDefaults(defaultFov = 95)) }
        live.play(instance, "fov-live-global-default")
        live.stop(instance)

        val kept = options.readText()
        Log.i(TAG, "global FOV options after exit:\n$kept")
        assertTrue("fov:0.625 expected in $kept", "fov:0.625" in kept.lines())
        assertEquals(95, GameOptionsFile(gameDir).player("1.21.1").fovDegrees)
    }

    private fun scrollToSlider(desc: String) {
        val h = device.displayHeight
        val w = device.displayWidth
        // Swipe gently without flinging so Field of view stops in the middle of the screen.
        repeat(30) {
            val bounds = runCatching { device.findObject(By.desc(desc))?.visibleBounds }.getOrNull()
            if (bounds != null && bounds.centerY() in (h / 4)..(h * 3 / 5)) return
            when {
                bounds != null && bounds.centerY() < h / 4 ->
                    device.swipe(w / 2, h * 9 / 20, w / 2, h * 11 / 20, 40)
                bounds != null ->
                    device.swipe(w / 2, h * 11 / 20, w / 2, h * 9 / 20, 40)
                device.findObject(By.text("Auto-jump")) != null ->
                    device.swipe(w / 2, h * 7 / 20, w / 2, h * 13 / 20, 60)
                else ->
                    device.swipe(w / 2, h * 13 / 20, w / 2, h * 7 / 20, 60)
            }
            device.waitForIdle()
        }
    }

    private fun visibleLabels(): List<String> =
        device.findObjects(By.pkg("com.crimsonlauncher"))
            .mapNotNull { obj -> obj.text?.takeIf { it.isNotBlank() } ?: obj.contentDescription?.takeIf { it.isNotBlank() } }
            .distinct()
            .take(30)

    private companion object {
        const val TAG = "FovLiveTest"
    }
}
