package com.phonelauncher.engine

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.frames.NativeFrameTimeSource
import com.phonelauncher.engine.game.GameActivity
import com.phonelauncher.engine.game.GameService
import com.phonelauncher.engine.launch.LaunchArgs
import com.phonelauncher.engine.launch.LwjglVersion
import com.phonelauncher.engine.launch.RuntimePlaceholders
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameEnv
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.runtime.RuntimeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Starts each pinned runtime inside the `:game` process, the way a real launch does, minus the renderer. */
@RunWith(AndroidJUnit4::class)
class JvmInGameProcessTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instrumentation.targetContext
    private val nativeLibDir = File(ctx.applicationInfo.nativeLibraryDir)

    @Test fun java8() = check(8)
    @Test fun java17() = check(17)
    @Test fun java21() = check(21)
    @Test fun java25() = check(25)

    @Test fun exitCodeIsRecorded8() = checkExit(8)
    @Test fun exitCodeIsRecorded17() = checkExit(17)
    @Test fun exitCodeIsRecorded25() = checkExit(25)

    /** The token travels launcher -> binder -> pipe -> boot class and lands in the game's arguments. */
    @Test fun tokenReachesTheGame() {
        val classes = classes("Echo")
        val out = File(classes, "token.txt").apply { delete() }
        val r = runInGame(runtimeHome(17), bootArgs(classes, "Echo", out.absolutePath, RuntimePlaceholders.ACCESS_TOKEN), token = PROBE_TOKEN)
        assertNull("launch failed: ${r.failure}", r.failure)
        assertEquals("exit record, log:\n${r.log}", "exitCode=0", r.exit)
        assertEquals(PROBE_TOKEN, out.readText())
        assertFalse("the token is in the game log", r.log.contains(PROBE_TOKEN))
    }

    @Test fun aMissingTokenStopsTheLaunch() {
        val classes = classes("Echo")
        val r = runInGame(runtimeHome(17), bootArgs(classes, "Echo", File(classes, "never.txt").absolutePath, RuntimePlaceholders.ACCESS_TOKEN), token = null)
        assertNull("the game ran: ${r.exit}", r.exit)
        assertTrue("launch failure: ${r.failure}", r.failure.orEmpty().contains("access token did not reach"))
    }

    /** A game screen recreated while its game runs shows that game again instead of failing the launch. */
    @Test fun aRecreatedScreenReattachesToTheRunningGame() {
        val classes = classes("Hold")
        val release = File(classes, "release-${System.nanoTime()}")
        var pidBefore: Int? = null
        var pidAfter: Int? = null
        var tasksAfter = 0
        var failedWhileRunning: String? = null
        val r = runInGame(runtimeHome(17), listOf("-cp", classes.absolutePath, "Hold", release.absolutePath)) { dir ->
            try {
                pidBefore = waitFor { gamePid() }
                Thread.sleep(3_000)
                ctx.getSystemService(ActivityManager::class.java).appTasks.forEach { runCatching { it.finishAndRemoveTask() } }
                Thread.sleep(2_000)
                startGame(dir)
                Thread.sleep(5_000)
                pidAfter = gamePid()
                tasksAfter = gameTasks(ctx)
                failedWhileRunning = File(dir, "launch-failed").takeIf { it.isFile }?.readText()
            } finally {
                release.createNewFile()
            }
        }
        assertNull("launch failure after the screen came back: $failedWhileRunning", failedWhileRunning)
        assertEquals("game process changed", pidBefore, pidAfter)
        assertEquals("game screens after reattaching", 1, tasksAfter)
        assertNull("launch failed: ${r.failure}", r.failure)
        assertEquals("exit record, log:\n${r.log}", "exitCode=0", r.exit)
    }

    /** GLFW calls a mouse button callback on the thread that polls, which is what a game that makes GL calls in its click handler needs. */
    @Test fun queuedInputReachesCallbacksOnThePollingThread() {
        assertEquals("probe-poller", clickThread(queuedInput = true))
    }

    /** Without the queue the callback runs on the thread that delivers the click, the case the queue exists to avoid. */
    @Test fun unqueuedInputRunsCallbacksOnTheDeliveringThread() {
        val thread = clickThread(queuedInput = false)
        assertTrue("callback ran on $thread", thread != "probe-poller")
    }

    /** Sodium's Video Settings looks up the fullscreen window's monitor among glfwGetMonitors() and crashes when it isn't there. */
    @Test fun fullscreenMonitorIsAListedMonitor333() = checkMonitors(LwjglVersion.V3_3_3)
    @Test fun fullscreenMonitorIsAListedMonitor343() = checkMonitors(LwjglVersion.V3_4_3)

    private fun checkMonitors(version: LwjglVersion) {
        val classes = classes("Monitors")
        val out = File(classes, "monitors-${version.dir}.txt").apply { delete() }
        val r = runInGame(runtimeHome(17), glfwArgs(version, bootArgs(classes, "Monitors", out.absolutePath)), env = GLFW_ENV)
        assertNull("launch failed: ${r.failure}", r.failure)
        assertEquals("exit record, log:\n${r.log}", "exitCode=0", r.exit)
        val lines = out.readLines()
        assertEquals(out.readText(), "monitors 1", lines[0])
        assertEquals(out.readText(), "primary listed true", lines[1])
        assertEquals(out.readText(), "modes 1", lines[2])
        assertTrue(out.readText(), Regex("current [1-9][0-9]*x[1-9][0-9]*").matches(lines[3]))
        assertEquals(out.readText(), "windowed monitor 0", lines[4])
        assertEquals(out.readText(), "fullscreen monitor listed true", lines[5])
        assertEquals(out.readText(), "back to windowed 0", lines[6])
    }

    /** [boot] with the LWJGL jars of [version] on its classpath and GLFW set up without a window surface. */
    private fun glfwArgs(version: LwjglVersion, boot: List<String>): List<String> {
        val files = EngineFiles(ctx).also { it.ensureLwjgl(version) }
        val jars = File(files.components, "lwjgl3/${version.dir}").listFiles { f -> f.name.endsWith(".jar") }.orEmpty().map { it.absolutePath }
        return listOf(
            "-Djava.library.path=${files.lwjglNatives(version).absolutePath}:${nativeLibDir.absolutePath}",
            "-Dglfwstub.windowWidth=800", "-Dglfwstub.windowHeight=600", "-Dglfwstub.initEgl=false",
        ) + boot.map { if (it.startsWith(boot[boot.indexOf("-cp") + 1])) (it + ":" + jars.joinToString(":")) else it }
    }

    private fun clickThread(queuedInput: Boolean): String {
        val classes = classes("InputThread")
        val out = File(classes, "input-$queuedInput.txt").apply { delete() }
        val stop = File(out.path + ".stop").apply { delete() }
        val args = glfwArgs(LwjglVersion.V3_3_3, bootArgs(classes, "InputThread", out.absolutePath))
        var seen = ""
        val r = runInGame(runtimeHome(8), args, queuedInput = queuedInput, env = GLFW_ENV) {
            waitFor { out.takeIf { f -> f.isFile && "ready" in f.readText() } }
            val m = ctx.resources.displayMetrics
            val ui = instrumentation.uiAutomation
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline && !(out.isFile && "click" in out.readText())) {
                ui.executeShellCommand("input tap ${m.widthPixels / 2} ${m.heightPixels / 2}").close()
                Thread.sleep(1_000)
            }
            seen = out.readText()
            stop.createNewFile()
        }
        assertNull("launch failed: ${r.failure}", r.failure)
        assertEquals("exit record, log:\n${r.log}\nprobe:\n$seen", "exitCode=0", r.exit)
        return seen.lineSequence().first { it.startsWith("click ") }.removePrefix("click ")
    }

    private fun classes(vararg names: String): File {
        val dir = File(ctx.filesDir, "jvmtest").apply { mkdirs() }
        for (n in names) ctx.assets.open("jvmtest/$n.class").use { input -> File(dir, "$n.class").outputStream().use { input.copyTo(it) } }
        return dir
    }

    private fun bootArgs(classes: File, main: String, vararg args: String): List<String> {
        val boot = File(ctx.filesDir, "jvmtest-boot/plboot.jar").apply { parentFile?.mkdirs() }
        ctx.assets.open("components/plboot/plboot.jar").use { input -> boot.outputStream().use { input.copyTo(it) } }
        return listOf("-Dpl.tokenFd=${RuntimePlaceholders.TOKEN_FD}", "-cp", "${boot.absolutePath}:${classes.absolutePath}", LaunchArgs.BOOT_MAIN, main) + args
    }

    private fun checkExit(major: Int) {
        val classes = classes("Exit")
        val r = runInGame(runtimeHome(major), listOf("-cp", classes.absolutePath, "Exit", "3"))
        assertNull("launch failed: ${r.failure}", r.failure)
        assertEquals("exit record, log:\n${r.log}", "exitCode=3", r.exit)
    }

    private fun check(major: Int) {
        val home = runtimeHome(major)
        Log.i(TAG, "page size ${Os.sysconf(android.system.OsConstants._SC_PAGESIZE)}, runtime $home")

        val version = runInGame(home, listOf("-version"))
        assertNull("launch failed: ${version.failure}", version.failure)
        assertEquals("exit record, log:\n${version.log}", "exitCode=0", version.exit)
        assertTrue("no version banner in log:\n${version.log}", version.log.contains("version \""))

        val classes = File(ctx.filesDir, "jvmtest").apply { mkdirs() }
        ctx.assets.open("jvmtest/Hello.class").use { input -> File(classes, "Hello.class").outputStream().use { input.copyTo(it) } }
        val out = File(classes, "out-$major.txt").apply { delete() }
        val hello = runInGame(home, listOf("-cp", classes.absolutePath, "Hello", out.absolutePath))
        assertNull("launch failed: ${hello.failure}", hello.failure)
        assertEquals("exit record, log:\n${hello.log}", "exitCode=0", hello.exit)
        val line = out.readText()
        Log.i(TAG, "Java $major said: $line")
        assertTrue(line, line.startsWith("hello ") && line.endsWith(" aarch64"))
    }

    private fun runtimeHome(major: Int): File = runBlocking {
        val manager = RuntimeManager(
            runtimesDir = File(ctx.filesDir, "test-runtimes"),
            downloadDir = File(ctx.cacheDir, "test-runtime-downloads"),
            nativeLibDir = nativeLibDir,
            http = OkHttpClient(),
            abi = EngineFiles.processAbi(),
            io = Dispatchers.IO,
        )
        File(manager.ensureRuntime(major).homeDir)
    }

    private class Result(val exit: String?, val failure: String?, val log: String)

    private fun runInGame(home: File, args: List<String>, token: String? = "0", queuedInput: Boolean = false, env: Map<String, String> = emptyMap(), during: ((File) -> Unit)? = null): Result {
        awaitNoGameProcess()
        val dir = File(ctx.cacheDir, "jvmtest-channel/${System.nanoTime()}").apply { mkdirs() }
        val channel = GameChannel(dir)
        NativeFrameTimeSource.create(channel.ring, 1024).close()
        val libDir = GameEnv.runtimeLibDir(home)
        GameLaunchSpec(
            instanceId = "jvmtest",
            minecraftVersion = "none",
            renderer = RendererId.MOBILEGLUES,
            rendererLibrary = "",
            eglLibrary = "",
            argv = listOf("java") + args,
            env = mapOf("JAVA_HOME" to home.absolutePath, "HOME" to dir.absolutePath, "TMPDIR" to ctx.cacheDir.absolutePath) + env,
            runtimeHome = home.absolutePath,
            jvmLibDir = GameEnv.jvmLibDir(home).absolutePath,
            ldLibraryPath = listOf(File(libDir, "jli"), libDir, File(if (EngineFiles.processAbi().is64Bit) "/system/lib64" else "/system/lib"), nativeLibDir)
                .joinToString(":") { it.absolutePath },
            nativeLibDir = nativeLibDir.absolutePath,
            gameDir = dir.absolutePath,
            sessionDir = dir.absolutePath,
            channelDir = dir.absolutePath,
            queuedInput = queuedInput,
        ).write()
        val conn = bindGame()
        try {
            if (token != null) GameService.sendToken(conn.binder, dir.absolutePath, token)
            startGame(dir)
            during?.invoke(dir)
            val failed = File(dir, "launch-failed")
            val deadline = System.currentTimeMillis() + TIMEOUT_MS
            while (System.currentTimeMillis() < deadline && !channel.exitFile.isFile && !failed.isFile) Thread.sleep(200)
        } finally {
            runCatching { ctx.unbindService(conn) }
        }
        awaitNoGameProcess()
        val failed = File(dir, "launch-failed")
        val log = File(dir, "latestlog.txt").takeIf { it.isFile }?.readText().orEmpty()
        Log.i(TAG, "log for $args:\n$log")
        return Result(channel.exitFile.takeIf { it.isFile }?.readText()?.trim(), failed.takeIf { it.isFile }?.readText(), log)
    }

    private fun startGame(dir: File) {
        ctx.startActivity(
            Intent(ctx, GameActivity::class.java)
                .putExtra(GameActivity.EXTRA_CHANNEL_DIR, dir.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private class GameConnection : ServiceConnection {
        val bound = CountDownLatch(1)
        lateinit var binder: IBinder
        override fun onServiceConnected(name: ComponentName?, service: IBinder) { binder = service; bound.countDown() }
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    /** Binds GameService the way the launcher does, which also starts the `:game` process. */
    private fun bindGame(): GameConnection {
        val conn = GameConnection()
        assertTrue(ctx.bindService(Intent(ctx, GameService::class.java), conn, Context.BIND_AUTO_CREATE))
        assertTrue("GameService did not connect", conn.bound.await(20, TimeUnit.SECONDS))
        return conn
    }

    private fun gamePid(): Int? = processPid(ctx, ":game")

    private fun <T : Any> waitFor(block: () -> T?): T {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) { block()?.let { return it }; Thread.sleep(200) }
        throw AssertionError("timed out")
    }

    private fun awaitNoGameProcess() {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val name = ctx.packageName + ":game"
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline && am.runningAppProcesses.orEmpty().any { it.processName == name }) Thread.sleep(200)
    }

    private companion object {
        const val TAG = "JvmInGameProcessTest"
        const val TIMEOUT_MS = 90_000L
        val GLFW_ENV = mapOf("FORCE_VSYNC" to "false", "AMETHYST_RENDERER" to "opengles2")
        const val PROBE_TOKEN = "eyJwbHByb2JlIjoxfQ.PlTokenProbe7f3a91c2d4.c2lnbmF0dXJl"
    }
}
