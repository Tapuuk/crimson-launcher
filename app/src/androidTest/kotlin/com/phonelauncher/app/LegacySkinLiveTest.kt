package com.phonelauncher.app

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SkinVariant
import com.phonelauncher.diagnostics.SessionFiles
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Live: plays a version before 1.7.6 (`-e mc`, 1.7.2 by default) as an offline player with a library skin, which the
 * boot jar answers in place of the dead skin link, on Krypton unless `-e renderer` names another. Needs
 * `-e liveNetwork true`.
 * `-e world true` then taps into a new world the way LaunchMatrixLiveTest does, screenshots the arm, and checks the
 * game asked for the player's skin.
 */
@RunWith(AndroidJUnit4::class)
class LegacySkinLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val args = InstrumentationRegistry.getArguments()
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", args.getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun anOfflinePlayersSkinShowsInAnOldVersion() = runBlocking {
        val mc = args.getString("mc") ?: "1.7.2"
        val player = graph.accounts().accounts.first().first { it.isOffline && it.username == LivePlay.PLAYER }
        val skin = graph.skins().add(colourBlockSkin(), SkinVariant.CLASSIC)
        graph.skins().setOffline(player.id, skin.id)
        val instance = live.installed("$mc live", mc, Loader.VANILLA, RendererId(args.getString("renderer") ?: RendererId.GL4ES.id))
        val launcher = graph.launcher()
        launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
        launcher.play(instance.id)
        val state = withTimeout(LivePlay.FIRST_FRAME_MS + 60_000) {
            launcher.state.first { it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended() }
        }
        assertTrue("$mc did not reach a first frame: $state", state is LaunchState.Playing)
        val output = File(graph.sessions().sessions(instance.id).first().maxBy { it.startedAtEpochMs }.dirPath, SessionFiles.GAME_OUTPUT)
        withTimeout(60_000) { while (!output.isFile || "skin fix on (offline)" !in output.readText()) delay(500) }
        delay(TITLE_WAIT_MS)
        live.shot("legacy-$mc-title")
        val world = args.getString("world") == "true"
        if (world) {
            enterWorld(instance, output)
            delay(WORLD_WAIT_MS)
            live.shot("legacy-$mc-world")
            shell("input keyevent ${android.view.KeyEvent.KEYCODE_F5}")
            delay(5_000)
            live.shot("legacy-$mc-third-person")
        }
        val log = output.readText()
        Log.i(LivePlay.TAG, "$mc skin lines: " + log.lines().filter { "PhoneLauncher" in it && "skin" in it })
        live.stop(instance)
        if (world) assertTrue("the world asked for no skin", "serving skin for ${LivePlay.PLAYER}" in log)
    }

    /** Singleplayer, Create New World on the list, Create New World on the create screen, as on 1.7's title screen. */
    private suspend fun enterWorld(instance: com.phonelauncher.core.model.Instance, log: File) {
        tapGui(instance, { it / 2f }, { it / 4f + 58 })
        delay(6_000)
        tapGui(instance, { it / 2f + 79 }, { it - 42f })
        delay(6_000)
        tapGui(instance, { it / 2f - 79 }, { it - 18f })
        withTimeout(WORLD_MS) {
            while (log.readText().let { "joined the game" !in it && "logged in with entity id" !in it }) {
                assertTrue("the game ended: ${graph.launcher().state.value}", graph.launcher().state.value is LaunchState.Playing)
                delay(1_000)
            }
        }
    }

    /** Taps a point in Minecraft's scaled GUI units, from the window size and guiScale in options.txt. */
    private fun tapGui(instance: com.phonelauncher.core.model.Instance, gx: (Float) -> Float, gy: (Float) -> Float) {
        val opts = File(graph.paths().gameDir(instance.id), "options.txt").readLines()
            .mapNotNull { l -> l.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
        val fbW = opts.getValue("overrideWidth").toInt()
        val fbH = opts.getValue("overrideHeight").toInt()
        val s = com.phonelauncher.engine.controls.Hotbar.guiScale(opts["guiScale"]?.toIntOrNull() ?: 0, fbW, fbH)
        val w = kotlin.math.ceil(fbW / s.toDouble()).toFloat()
        val h = kotlin.math.ceil(fbH / s.toDouble()).toFloat()
        val m = live.context.resources.displayMetrics
        val ratio = maxOf(m.widthPixels, m.heightPixels).toFloat() / maxOf(fbW, fbH)
        shell("input tap ${(gx(w) * s * ratio).toInt()} ${(gy(h) * s * ratio).toInt()}")
    }

    private fun shell(cmd: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
    }

    /** Blue head, red body, yellow arms, green legs: easy to tell from Steve. */
    private fun colourBlockSkin(): ByteArray {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) { for (y in y0 until y1) for (x in x0 until x1) bmp.setPixel(x, y, c) }
        fill(0, 0, 32, 16, Color.BLUE)
        fill(0, 16, 16, 32, Color.GREEN)
        fill(16, 16, 40, 32, Color.RED)
        fill(40, 16, 56, 32, Color.YELLOW)
        fill(16, 48, 32, 64, Color.GREEN)
        fill(32, 48, 48, 64, Color.YELLOW)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private companion object {
        const val TITLE_WAIT_MS = 30_000L
        const val WORLD_WAIT_MS = 20_000L
        const val WORLD_MS = 5 * 60_000L
    }
}
