package com.phonelauncher.app

import android.app.ActivityManager
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.core.model.Loader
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
 * Live: the Game settings tab on a real instance. The Battery preset is picked by tapping it on the instance's Game
 * tab, `options.txt` is read back for the keys that version knows, and the game is started with it. Needs
 * `-e liveNetwork true`. `-e versions 1.16.5,1.21.1` picks the versions; both run by default.
 */
@RunWith(AndroidJUnit4::class)
class GameSettingsLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val created = mutableListOf<String>()

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        graph.settings().update { it.copy(firstRunDone = true) }
        live.offlinePlayer()
    }

    @After fun cleanUp() {
        val am = live.context.getSystemService(ActivityManager::class.java)
        am.runningAppProcesses.orEmpty().filter { it.processName.endsWith(":game") }.forEach { android.os.Process.killProcess(it.pid) }
        runBlocking { created.forEach { id -> graph.instances().get(id)?.let { graph.instances().delete(id) } } }
    }

    @Test fun batteryPresetBeforeAndAfter118() = runBlocking {
        val versions = InstrumentationRegistry.getArguments().getString("versions")?.split(',')?.map { it.trim() } ?: listOf("1.16.5", "1.21.1")
        versions.forEach { pickBatteryAndPlay(it) }
    }

    private suspend fun pickBatteryAndPlay(mc: String) {
        val name = "Game tab $mc"
        val instance = live.installedAsIs(name, mc, Loader.VANILLA)
        created += instance.id
        val options = File(graph.paths().gameDir(instance.id), "options.txt")
        if (InstrumentationRegistry.getArguments().getString("prime") == "true") {
            live.play(instance, "game-tab-$mc-prime")
            live.stop(instance)
        }
        assertTrue("options.txt before any preset", !options.isFile || "maxFps:30" !in options.readText())

        live.context.startActivity(Intent(live.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.waitForIdle()
        PageSizeNotice.dismiss()
        device.wait(Until.findObject(By.text(name)), 20_000).also { assertNotNull("no $name tile", it) }.click()
        device.wait(Until.findObject(By.text("Game")), 20_000).also { assertNotNull("no Game tab", it) }.click()
        device.wait(Until.findObject(By.text("Battery")), 10_000).also { assertNotNull("no Battery preset", it) }
        live.shot("game-tab-$mc-before")
        device.findObject(By.text("Battery")).click()
        withTimeout(10_000) { while (!options.isFile || "maxFps:30" !in options.readText()) delay(200) }
        delay(1_000)
        live.shot("game-tab-$mc")

        val written = options.readText()
        Log.i(TAG, "$mc options after Battery:\n$written")
        val after118 = !mc.startsWith("1.") || mc.split('.')[1].toInt() >= 18
        assertTrue("renderDistance:6 in $written", "renderDistance:6" in written)
        assertTrue("maxFps:30 in $written", "maxFps:30" in written)
        assertTrue("simulationDistance only from 1.18, after118=$after118", ("simulationDistance:5" in written) == after118)
        if (after118) assertTrue("renderClouds:\"false\" in $written", "renderClouds:\"false\"" in written) else assertTrue("renderClouds:false in $written", "renderClouds:false" in written)
        if (mc.startsWith("26.")) assertTrue("see-through leaves off in $written", "graphicsPreset:\"custom\"" in written && "cutoutLeaves:false" in written)
        assertEquals(50, graph.instances().get(instance.id)?.settings?.resolutionScalePercent)

        device.pressHome()
        live.play(instance, "game-tab-$mc-title")
        live.stop(instance)
        val kept = options.readText()
        Log.i(TAG, "$mc options after the game exited:\n$kept")
        assertTrue("game kept renderDistance:6 in $kept", "renderDistance:6" in kept)
        assertTrue("game kept maxFps:30 in $kept", "maxFps:30" in kept)
        if (mc.startsWith("26.")) assertTrue("game kept see-through leaves off in $kept", "cutoutLeaves:false" in kept)
    }

    private companion object {
        const val TAG = "GameSettingsLive"
    }
}
