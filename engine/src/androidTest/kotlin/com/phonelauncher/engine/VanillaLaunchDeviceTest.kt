package com.phonelauncher.engine

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.GameEnv
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Optional

/**
 * Installs vanilla [VERSION] (or `-e mcVersion <id>`) from Mojang and launches it through [EngineImpl].
 * Needs the network, so it only runs with `-Pandroid.testInstrumentationRunnerArguments.liveNetwork=true`.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class VanillaLaunchDeviceTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paths = TestPaths(File(ctx.filesDir, "live-game"))
    private val client = liveClient()

    @Before fun requireOptIn() = requireLiveNetwork()

    @Test fun mobileGlues() = run(RendererId.MOBILEGLUES, GraphicsApi.OPENGL)

    /** Krypton Wrapper only runs up to 1.16.5, so this needs `-e mcVersion 1.12.2` or similar. */
    @Test fun krypton() = run(RendererId.GL4ES, GraphicsApi.OPENGL)

    @Test fun zink() {
        assumeTrue("no Vulkan 1.1", ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000))
        run(RendererId.ZINK, GraphicsApi.OPENGL)
    }

    @Test fun nativeVulkan() {
        assumeTrue("no Vulkan 1.1", ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000))
        run(RendererId.NATIVE_VULKAN, GraphicsApi.VULKAN)
    }

    /**
     * A JVM fatal error early in startup writes hs_err with the full command line. Nothing of the account may
     * reach the session folder: not the token, uuid, xuid or player name.
     */
    @Test fun fatalErrorLeavesNoAccountValuesInTheSession() = runBlocking {
        val instance = install()
        val engine = engine()
        val session = TestSession(File(paths.sessionsDir(instance.id), "crash-${System.currentTimeMillis()}"))
        val handle = engine.launch(instance, config(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, CRASH_ARGS + "-Dpl.run=token"), probeAccount, session)
        val exit = withTimeout(5 * 60_000) { handle.awaitExit() }
        Log.i(TAG, "crash run: $exit")
        val files = session.dir.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(session.dir)} (${it.length()} bytes)" }.toList()
        Log.i(TAG, "session files: $files")
        val leaks = filesContaining(session.dir, ACCOUNT_VALUES)
        Log.i(TAG, "token grep of ${session.dir}: ${if (leaks.isEmpty()) "no matches" else leaks.joinToString()}")

        assertEquals("exit $exit", ExitReason.NATIVE_CRASH, exit.reason)
        assertTrue("no hs_err in $files", session.dir.listFiles().orEmpty().any { it.name.startsWith("hs_err_pid") })
        assertTrue("no native-crash.txt in $files", File(session.dir, "native-crash.txt").isFile)
        assertTrue("account values in the session: $leaks", leaks.isEmpty())
        assertTrue("the hs_err command line is not there", hsErr(session.dir).contains("-Dpl.run=token"))
    }

    /**
     * A game killed in the background must not come back with its old launch, and the next launch must run
     * with its own arguments and session.
     */
    @Test fun consecutiveLaunchesEachUseTheirOwnArgsAndSession() = runBlocking {
        val instance = install()
        val engine = engine()
        val sessionA = TestSession(File(paths.sessionsDir(instance.id), "a-${System.currentTimeMillis()}"))
        val a = engine.launch(instance, config(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, listOf("-Dpl.run=first")), probeAccount, sessionA)
        val pidA = withTimeout(60_000) {
            a.state.first { it !is GameState.Preparing }
            var pid: Int? = null
            while (pid == null) { pid = processPid(ctx, ":game"); delay(100) }
            pid
        }
        delay(5_000)
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        delay(2_000)
        Process.killProcess(pidA)
        val exitA = withTimeout(30_000) { a.awaitExit() }
        Log.i(TAG, "first launch: $exitA")
        delay(8_000)
        assertNull("a game process came back after the kill", processPid(ctx, ":game"))
        assertEquals("game tasks left after the kill", 0, gameTasks(ctx))

        val sessionB = TestSession(File(paths.sessionsDir(instance.id), "b-${System.currentTimeMillis()}"))
        val b = engine.launch(instance, config(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, CRASH_ARGS + "-Dpl.run=second"), probeAccount, sessionB)
        val exitB = withTimeout(5 * 60_000) { b.awaitExit() }
        Log.i(TAG, "second launch: $exitB")
        val second = hsErr(sessionB.dir)
        assertEquals("second exit $exitB", ExitReason.NATIVE_CRASH, exitB.reason)
        assertTrue("second launch ran without its own args", second.contains("-Dpl.run=second"))
        assertFalse("second launch ran with the first one's args", second.contains("-Dpl.run=first"))
        assertTrue("the first session got the second launch's crash", sessionA.dir.listFiles().orEmpty().none { it.name.startsWith("hs_err_pid") })
        assertEquals("game tasks left after the second launch", 0, gameTasks(ctx))
    }

    private fun run(renderer: RendererId, api: GraphicsApi) = runBlocking {
        val instance = install()
        val session = TestSession(File(paths.sessionsDir(instance.id), "${renderer.id}-${System.currentTimeMillis()}"))
        val started = System.nanoTime()
        val handle = engine().launch(instance, config(renderer, api, listOfNotNull(arg("jvmArg")), extraEnv()), probeAccount, session)
        val reached = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) {
            handle.state.first { (it is GameState.Running && it.firstFrameAtNanos != null) || it is GameState.Exited }
        } ?: handle.state.value
        val toFrameMs = (reached as? GameState.Running)?.firstFrameAtNanos?.let { (it - started) / 1_000_000 }
        Log.i(TAG, "${renderer.id}: state $reached, first frame ${toFrameMs ?: "none"} ms after launch")

        val settled = ArrayList<Long>()
        val frames = if (reached is GameState.Running) drainFrames(handle, settled) else LongArray(0)
        val drainEnd = System.nanoTime()
        val stillRunning = handle.state.value is GameState.Running
        val pipeStall = stillRunning && ranThenStopped(settled.toLongArray() + frames, drainEnd) && renderThreadStuckOnEmulatorPipe()
        handle.stop()
        val exit = withTimeout(30_000) { handle.awaitExit() }
        Log.i(TAG, "${renderer.id}: ${frames.size} frames in ${drainMs / 1000} s, exit $exit, notes ${session.notes()}")
        val gameLog = File(handle.gameDir, "logs/latest.log").takeIf { it.isFile }?.readText().orEmpty()
        dumpLogs(handle.gameDir, session.dir)
        val leaks = filesContaining(session.dir, ACCOUNT_VALUES)
        Log.i(TAG, "token grep of ${session.dir}: ${if (leaks.isEmpty()) "no matches" else leaks.joinToString()}")

        assertTrue("account values in the session: $leaks", leaks.isEmpty())
        if (api == GraphicsApi.VULKAN) {
            assumeFalse("this GPU lacks Vulkan extensions the game requires", gameLog.contains("does not support required extensions"))
        }
        assertTrue("never reached a first frame: $reached", reached is GameState.Running)
        val crash = File(session.dir, "native-crash.txt").takeIf { it.isFile }?.readText().orEmpty()
        assumeFalse(EMULATOR_PIPE_ABORT, !stillRunning && "QemuPipeStream10writeFully" in crash && "s_glTexSubImage2D" in crash)
        assertTrue("the game stopped during the ${drainMs / 1000} s run: $exit", stillRunning)
        val gaps = emptyWindows(frames, (reached as GameState.Running).firstFrameAtNanos!!)
        assumeFalse(EMULATOR_PIPE_STALL, pipeStall)
        assertTrue("only ${frames.size} frames in ${drainMs / 1000} s", frames.size >= MIN_FRAMES)
        assertTrue("no frames in the ${WINDOW_MS / 1000} s windows $gaps of the run", gaps.isEmpty())
        if (api == GraphicsApi.VULKAN) {
            assertTrue("frames did not come from vkQueuePresentKHR: ${session.notes()}", session.notes().any { it.contains("frame source vk_present") })
        }
    }

    /**
     * Drains for [DRAIN_MS] and returns the frame timestamps. The drain starts at least [SETTLE_MS] after the first
     * frame, once frames have come for [STEADY_MS] without a [SETTLE_GAP_MS] gap, or after [MAX_SETTLE_MS]: a slow
     * emulator draws nothing while it builds the block atlas, which is loading, not a stall. The frames since the
     * last such gap go to [settled].
     */
    private suspend fun drainFrames(handle: GameHandle, settled: MutableList<Long>): LongArray {
        val buf = LongArray(4096)
        val start = System.nanoTime()
        var steadyFrom = start
        while (handle.state.value is GameState.Running) {
            val n = handle.frames.drain(buf)
            for (i in 0 until n) {
                if (buf[i] - (settled.lastOrNull() ?: start) > SETTLE_GAP_MS * 1_000_000) {
                    settled.clear()
                    steadyFrom = buf[i]
                }
                settled += buf[i]
            }
            val now = System.nanoTime()
            val quiet = now - (settled.lastOrNull() ?: start) > SETTLE_GAP_MS * 1_000_000
            if (now - start >= SETTLE_MS * 1_000_000 && !quiet && now - steadyFrom >= STEADY_MS * 1_000_000) break
            if (now - start >= MAX_SETTLE_MS * 1_000_000) break
            delay(250)
        }
        Log.i(TAG, "drain starts ${(System.nanoTime() - start) / 1_000_000} ms after the first frame, after ${settled.size} steady frames")
        val out = ArrayList<Long>()
        val deadline = System.currentTimeMillis() + drainMs
        while (System.currentTimeMillis() < deadline && handle.state.value is GameState.Running) {
            val n = handle.frames.drain(buf)
            for (i in 0 until n) out += buf[i]
            delay(250)
        }
        Log.i(TAG, "drained ${out.size} frames, dropped ${handle.frames.droppedCount()}")
        return out.toLongArray()
    }

    /** Indexes of the [WINDOW_MS] slices of the drain window that have no frame. */
    private fun emptyWindows(frames: LongArray, firstFrameAtNanos: Long): List<Int> {
        if (frames.isEmpty()) return listOf(0)
        val start = frames.first()
        val windows = (drainMs / WINDOW_MS).toInt()
        val counts = IntArray(windows)
        for (ts in frames) {
            val i = ((ts - start) / 1_000_000 / WINDOW_MS).toInt()
            if (i in 0 until windows) counts[i]++
        }
        val hit = BooleanArray(windows) { counts[it] > 0 }
        Log.i(TAG, "frames per ${WINDOW_MS / 1000} s window: ${counts.joinToString()}")
        Log.i(TAG, "frames span ${(frames.last() - start) / 1_000_000} ms, starting ${(start - firstFrameAtNanos) / 1_000_000} ms after the first")
        return (0 until windows - 1).filter { !hit[it] } + listOfNotNull((windows - 1).takeIf { !hit[it] })
    }

    /**
     * Whether the game presented [MIN_FRAMES] frames with no [WINDOW_MS] gap between them, and then none for the
     * last [WINDOW_MS] up to [endNanos]: the shape of the emulator stall, unlike frames that never arrive at all.
     */
    private fun ranThenStopped(frames: LongArray, endNanos: Long): Boolean {
        if (frames.size < MIN_FRAMES) return false
        val window = WINDOW_MS * 1_000_000
        val steady = (1 until frames.size).all { frames[it] - frames[it - 1] < window }
        Log.i(TAG, "${frames.size} frames since the first, steady $steady, last ${(endNanos - frames.last()) / 1_000_000} ms before the end")
        return steady && endNanos - frames.last() >= window
    }

    /**
     * Whether the game's busiest thread spins on reads of the emulator's GL pipe that return nothing, and writes
     * nothing, for 2 s. A rendering thread also spends its time in the kernel on that pipe, but it writes GL
     * commands to it all the time. Its wchan and syscall read as running either way, so the stall is told from
     * the thread's I/O counters. The JVM doesn't always rename the native thread to "Render thread", so the
     * thread is picked by CPU time.
     */
    private fun renderThreadStuckOnEmulatorPipe(): Boolean {
        val pid = ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .firstOrNull { it.processName == ctx.packageName + ":game" }?.pid ?: return false
        val onPipe = File("/proc/$pid/fd").listFiles().orEmpty()
            .any { runCatching { Os.readlink(it.path) }.getOrNull().orEmpty().contains("goldfish_pipe") }
        if (!onPipe) return false
        fun sample(): Map<String, Map<String, Long>> = File("/proc/$pid/task").listFiles().orEmpty().mapNotNull { task ->
            runCatching {
                val stat = File(task, "stat").readText().substringAfterLast(") ").split(' ')
                val io = File(task, "io").readLines().associate { it.substringBefore(':') to it.substringAfter(':').trim().toLong() }
                task.name to io + mapOf("cpu" to stat[11].toLong() + stat[12].toLong())
            }.getOrNull()
        }.toMap()
        val before = sample()
        Thread.sleep(2_000)
        val (tid, delta) = sample().mapNotNull { (tid, a) ->
            val b = before[tid] ?: return@mapNotNull null
            tid to a.mapValues { (k, v) -> v - (b[k] ?: v) }
        }.maxByOrNull { it.second["cpu"] ?: 0 } ?: return false
        val name = runCatching { File("/proc/$pid/task/$tid/comm").readText().trim() }.getOrDefault("?")
        Log.i(TAG, "busiest thread $name over 2 s: $delta")
        return (delta["cpu"] ?: 0) >= 100 && (delta["syscr"] ?: 0) >= 10_000 &&
            delta["rchar"] == 0L && delta["wchar"] == 0L && delta["syscw"] == 0L
    }

    private fun engine() = EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty())

    private fun config(renderer: RendererId, api: GraphicsApi, jvmArgs: List<String>, env: Map<String, String> = emptyMap()) =
        LaunchConfig(renderer, api, HEAP_MB, jvmArgs, env, emptyList())

    private fun arg(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    /**
     * `-e env K=V;K=V` adds game environment variables. `-e mg key=value,key=value` overrides MobileGlues
     * settings by pointing MG_DIR_PATH at a config written here.
     */
    private fun extraEnv(): Map<String, String> {
        val env = arg("env")?.split(';')?.filter { '=' in it }?.associate { it.substringBefore('=') to it.substringAfter('=') }.orEmpty()
        val mg = arg("mg") ?: return env
        val settings = Json.parseToJsonElement(GameEnv.mobileGluesConfig()).jsonObject.toMutableMap()
        mg.split(',').filter { '=' in it }.forEach { val v = it.substringAfter('='); settings[it.substringBefore('=')] = v.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(v) }
        val dir = File(ctx.cacheDir, "mg-test").apply { deleteRecursively(); mkdirs() }
        File(dir, "config.json").writeText(JsonObject(settings).toString())
        Log.i(TAG, "MobileGlues config ${JsonObject(settings)}")
        return env + ("MG_DIR_PATH" to dir.absolutePath)
    }

    private val version = arg("mcVersion") ?: VERSION
    private val drainMs = arg("drainSeconds")?.toLong()?.times(1000) ?: DRAIN_MS

    private suspend fun install(): Instance {
        val id = if (version == VERSION) ID else "live" + version.filter { it.isLetterOrDigit() }
        return liveInstall(paths, client, Instance(id, id, version, Loader.VANILLA, createdAtEpochMs = 0))
    }

    private fun hsErr(dir: File): String =
        dir.listFiles().orEmpty().filter { it.name.startsWith("hs_err_pid") }.joinToString("\n") { it.readText() }

    private fun dumpLogs(gameDir: File, sessionDir: File) {
        val files = listOf(File(gameDir, "logs/latest.log")) + sessionDir.walk().filter { it.isFile }.toList()
        files.filter { it.isFile }.forEach { f ->
            Log.i(TAG, "==== ${f.absolutePath} (${f.length()} bytes)")
            f.readLines().takeLast(400).chunked(40).forEach { Log.i(TAG, it.joinToString("\n")) }
        }
    }

    private companion object {
        const val TAG = "VanillaLaunchDeviceTest"
        const val ID = "live262"

        /**
         * The emulator's guest GLES encoder sizes a 2D texture upload with GL_UNPACK_IMAGE_HEIGHT, which only
         * applies to 3D uploads. 26.2 leaves it at 6144 after its cube map uploads, so a later 512x64
         * glTexSubImage2D is declared as 12 MB, the pipe write faults past the game's buffer, and host and guest
         * then wait on each other forever. Real GPUs ignore the value for 2D uploads.
         */
        const val EMULATOR_PIPE_STALL =
            "frames stopped while the render thread polls the emulator's GL pipe, the emulator's deadlock on 2D uploads after GL_UNPACK_IMAGE_HEIGHT is set"
        /** The same upload on Android 8, where the guest encoder aborts on the faulting pipe write instead of waiting. */
        const val EMULATOR_PIPE_ABORT =
            "the game aborted in the emulator's GL encoder on a glTexSubImage2D pipe write, the Android 8 form of the emulator bug"
        const val VERSION = "26.2"
        const val HEAP_MB = 1024
        const val FIRST_FRAME_TIMEOUT_MS = 5 * 60_000L
        const val SETTLE_MS = 5_000L
        const val SETTLE_GAP_MS = 2_000L
        const val STEADY_MS = 10_000L
        const val MAX_SETTLE_MS = 120_000L
        const val DRAIN_MS = 60_000L
        const val WINDOW_MS = 10_000L
        const val MIN_FRAMES = 20

        /** A Microsoft-type account whose values are easy to grep for; the game only fails to verify them online. */
        const val PROBE_TOKEN = "eyJwbHByb2JlIjoxfQ.PlTokenProbe7f3a91c2d4.c2lnbmF0dXJl"
        const val PROBE_UUID = "5f2c0d9e8b7a4c3d9e1f0a2b3c4d5e6f"
        const val PROBE_XUID = "2535478123456789"
        const val PROBE_NAME = "PlProbePlayer"
        val probeAccount = Account("probe", PROBE_NAME, PROBE_UUID, PROBE_XUID, ownsGame = true,
            accessToken = PROBE_TOKEN, accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.MICROSOFT)
        val ACCOUNT_VALUES = listOf(PROBE_TOKEN, "PlTokenProbe7f3a91c2d4", PROBE_UUID, "5f2c0d9e-8b7a-4c3d-9e1f-0a2b3c4d5e6f", PROBE_XUID, PROBE_NAME)

        /** Aborts the JVM at its first ClassNotFoundException, which class loading throws within the first second. */
        val CRASH_ARGS = listOf("-XX:+UnlockDiagnosticVMOptions", "-XX:AbortVMOnException=java.lang.ClassNotFoundException")
    }
}
