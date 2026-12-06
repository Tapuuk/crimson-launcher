package com.phonelauncher.app

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionSummary
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.engine.frames.RingLiveStats
import com.phonelauncher.engine.launch.GameChannel
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import java.io.File

/** Installs and plays real instances through the app's own install work and Play, for the live tests. */
class LivePlay {
    val context: Context = ApplicationProvider.getApplicationContext()
    val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** Plays [instance] until the title screen has shown for a while, screenshots it, and returns when (nanoTime). */
    suspend fun play(instance: Instance, shotName: String): Long {
        val launcher = graph.launcher()
        launcher.firstFrameTimeoutMs = FIRST_FRAME_MS
        launcher.play(instance.id)
        val state = withTimeout(FIRST_FRAME_MS + 60_000) { launcher.state.first { it is LaunchState.Playing || it is LaunchState.NoPicture || it.ended() } }
        Log.i(TAG, "${instance.name}: $state")
        assertTrue("${instance.name} did not reach a first frame: $state", state is LaunchState.Playing)
        val log = File(graph.paths().gameDir(instance.id), "logs/latest.log")
        withTimeout(TITLE_MS) {
            while (!log.isFile || TITLE_LINE !in log.readText()) {
                assertTrue("the game ended before the title screen: ${launcher.state.value}", launcher.state.value is LaunchState.Playing)
                PageSizeNotice.dismiss()
                delay(1_000)
            }
        }
        val ring = File(graph.paths().cacheDir, "engine-launch").listFiles().orEmpty()
            .map { GameChannel(it).ring }.filter { it.isFile }.maxBy { it.lastModified() }
        Log.i(TAG, "${instance.name}: sound engine started; waiting for ${STEADY_MS / 1000} s of steady frames in $ring")
        val started = System.nanoTime()
        val live = withTimeout(TITLE_MS) {
            var steadySince = Long.MAX_VALUE
            RingLiveStats.flow(ring).first { stats ->
                assertTrue("the game ended on the title screen: ${launcher.state.value}", launcher.state.value is LaunchState.Playing)
                PageSizeNotice.dismiss()
                val now = System.nanoTime()
                if (stats.fps <= 0f) steadySince = Long.MAX_VALUE else if (steadySince == Long.MAX_VALUE) steadySince = now
                now - steadySince >= STEADY_MS * 1_000_000
            }
        }
        val at = System.nanoTime()
        shot(shotName)
        val shown = RingLiveStats.flow(ring).first()
        Log.i(TAG, "${instance.name}: steady after ${(at - started) / 1_000_000} ms; the overlay's source read " +
            "${"%.1f".format(live.fps)} FPS before the screenshot and ${"%.1f".format(shown.fps)} FPS after it")
        return at
    }

    /** Stops the game the way the launcher's stop does and returns its session once the recorder has finished it. */
    suspend fun stop(instance: Instance): SessionSummary {
        val launcher = graph.launcher()
        launcher.cancel()
        withTimeout(60_000) { launcher.state.first { it is LaunchState.Idle } }
        launcher.firstFrameTimeoutMs = com.phonelauncher.app.launch.LaunchController.FIRST_FRAME_TIMEOUT_MS
        return withTimeout(60_000) {
            var newest: SessionSummary
            while (true) {
                newest = graph.sessions().sessions(instance.id).first().maxBy { it.startedAtEpochMs }
                if (newest.exit != null && !File(newest.dirPath, SessionFiles.RECORDING_MARKER).exists()) break
                delay(500)
            }
            newest
        }
    }

    /**
     * Auto-setup picks Zink on the emulators, whose gfxstream Vulkan lacks what Zink needs and crashes it, so the
     * instance is set to MobileGlues the way a player overrides the renderer.
     */
    suspend fun installed(name: String, mc: String, loader: Loader, renderer: RendererId = RendererId.MOBILEGLUES): Instance {
        val instance = installedAsIs(name, mc, loader)
        val api = if (renderer == RendererId.NATIVE_VULKAN) GraphicsApi.VULKAN else GraphicsApi.OPENGL
        return instance.copy(settings = instance.settings.copy(rendererOverride = renderer, graphicsApiOverride = api))
            .also { graph.instances().update(it) }
    }

    suspend fun installedAsIs(name: String, mc: String, loader: Loader): Instance {
        graph.instances().instances().first().firstOrNull { it.name == name && it.installed }?.let { return it }
        graph.instances().instances().first().filter { it.name == name }.forEach { graph.instances().delete(it.id) }
        val created = graph.instances().create(name, mc, loader, null)
        val started = System.nanoTime()
        graph.installWork().installInstance(created.id, deleteOnFailure = false)
        val end = withTimeout(INSTALL_MS) {
            graph.installWork().instance(created.id).first { it is InstallStatus.Done || it is InstallStatus.Failed }
        }
        Log.i(TAG, "$name installed in ${(System.nanoTime() - started) / 1_000_000_000} s: $end")
        assertTrue("install of $name: $end", end is InstallStatus.Done)
        return graph.instances().get(created.id)!!.also { assertTrue("$name not marked installed", it.installed) }
    }

    /**
     * An offline player needs a Microsoft account that owns the game verified on this phone. The test has no such
     * account, so it sets the flag that verification leaves before the account manager first reads it.
     */
    suspend fun offlinePlayer() {
        val flags = File(context.noBackupFilesDir, "auth/flags.json")
        if (!flags.isFile || "true" !in flags.readText()) {
            flags.parentFile!!.mkdirs()
            flags.writeText("""{"offlineUnlocked":true}""")
        }
        val accounts = graph.accounts()
        val player = accounts.accounts.first().firstOrNull { it.isOffline && it.username == PLAYER } ?: accounts.createOffline(PLAYER)
        accounts.setActive(player.id)
    }

    /** The resumed activity's class name, from the activity manager. */
    fun resumed(): String {
        val out = ui.executeShellCommand("dumpsys activity activities").let { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
        }
        val line = out.lineSequence().firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }.orEmpty()
        return Regex("""\{[^ ]+ [^ ]+ ([^ /]+)/([^ }]+)""").find(line)?.groupValues?.get(2).orEmpty()
    }

    suspend fun shot(name: String) {
        PageSizeNotice.dismiss()
        val bitmap = ui.takeScreenshot() ?: return Unit.also { Log.w(TAG, "no screenshot for $name") }
        save(name, bitmap)
    }

    fun save(name: String, bitmap: android.graphics.Bitmap) {
        val file = File(context.filesDir, "$SHOTS/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${file.path}")
    }

    companion object {
        const val TAG = "PlayLiveTest"
        const val PLAYER = "PlLiveTest"
        const val SHOTS = "play-live-shots"
        const val TITLE_LINE = "Sound engine started"
        const val INSTALL_MS = 40 * 60_000L
        const val FIRST_FRAME_MS = 5 * 60_000L
        const val TITLE_MS = 10 * 60_000L
        const val STEADY_MS = 10_000L
    }
}

fun LaunchState.ended() = this is LaunchState.Crashed || this is LaunchState.Failed || this is LaunchState.NeedsSignIn
