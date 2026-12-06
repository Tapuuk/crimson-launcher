package com.phonelauncher.app

import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * Live: Fabric 1.21.10 with Sodium 0.7.3 goes fullscreen (F11), then opens Video Settings. Sodium sizes its
 * fullscreen resolution slider from the window's monitor and crashed when GLFW named a monitor the game doesn't know.
 */
@RunWith(AndroidJUnit4::class)
class SodiumVideoSettingsLiveTest {
    private val live = LivePlay()
    private val graph = live.graph

    @Test
    fun videoSettingsOpenInFullscreen() = runBlocking<Unit> {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        val instance = live.installed(INSTANCE, "1.21.10", Loader.FABRIC)
        val game = graph.paths().gameDir(instance.id)

        val jar = File(live.context.cacheDir, SODIUM_FILE)
        if (!jar.isFile || sha1(jar) != SODIUM_SHA1) URL(SODIUM_URL).openStream().use { input -> jar.outputStream().use { input.copyTo(it) } }
        assertEquals(SODIUM_SHA1, sha1(jar))
        val mods = graph.modInstaller()
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
        mods.install(jar, ModMetadata(ModSource.LOCAL, modId = "sodium", name = "Sodium", version = "0.7.3", sha1 = SODIUM_SHA1), instance)

        live.play(instance, "sodium-video-title")
        val log = File(game, "logs/latest.log")
        sh("input keyevent ${KeyEvent.KEYCODE_F11}")
        delay(3_000)
        val shots = File(live.context.filesDir, LivePlay.SHOTS)
        WorldEntry(live, shots, "sodium-video").openVideoSettings(instance)
        for (second in 0 until 15) {
            if (CRASH in log.readText() || graph.launcher().state.value !is LaunchState.Playing) break
            delay(1_000)
        }
        live.shot("sodium-video-settings")
        val text = log.readText()
        assertTrue("the game did not go fullscreen", "fullscreen:true" in File(game, "options.txt").readText())
        assertFalse("Video Settings crashed:\n${text.substringAfter(CRASH).take(2_000)}", CRASH in text)
        assertTrue("the game ended: ${graph.launcher().state.value}", graph.launcher().state.value is LaunchState.Playing)
        live.stop(instance)
    }

    private fun sh(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }

    private fun sha1(file: File): String =
        MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val INSTANCE = "Fabric 1.21.10 Sodium"
        const val CRASH = "The maximum value must be greater than the minimum value"
        const val SODIUM_FILE = "sodium-fabric-0.7.3+mc1.21.10.jar"
        const val SODIUM_URL = "https://cdn.modrinth.com/data/AANobbMI/versions/sFfidWgd/sodium-fabric-0.7.3%2Bmc1.21.10.jar"
        const val SODIUM_SHA1 = "1c3ffa862d9fa4479abf67a88527907d60237248"
    }
}
