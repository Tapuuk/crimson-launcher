package com.phonelauncher.engine.game

import android.app.Application
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.Surface
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.engine.exit.CrashArtifacts
import com.phonelauncher.engine.exit.DeathHint
import com.phonelauncher.engine.exit.ExitClassifier
import com.phonelauncher.engine.exit.SessionScrubber
import com.phonelauncher.engine.frames.NativeFrameTimeSource
import com.phonelauncher.engine.frames.CompatLibs
import com.phonelauncher.engine.frames.PlHookNative
import com.phonelauncher.engine.frames.RingLayout
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.launch.RuntimePlaceholders
import com.phonelauncher.engine.runtime.RuntimeManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.lwjgl.glfw.CallbackBridge
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import net.kdt.pojavlaunch.Logger
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.utils.JREUtils
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs the game JVM inside the `:game` process. The JVM can start once per process; the process ends with it.
 *
 * Order matters: environment and LD_LIBRARY_PATH, renderer, JVM libraries, the engine's exit and dlopen hooks,
 * then libplhook's hooks (they chain on top of the engine's), then launchJVM.
 */
class GameRunner(
    private val app: Application,
    private val spec: GameLaunchSpec,
    private val accessToken: String,
) {
    private val channel = GameChannel(File(spec.channelDir))
    private val sessionDir = File(spec.sessionDir)
    private val closed = AtomicBoolean(false)
    @Volatile private var session: DiagnosticsSession? = null
    @Volatile private var frames: NativeFrameTimeSource? = null
    @Volatile private var tokenReadEnd: ParcelFileDescriptor? = null

    fun start(surface: Surface, windowWidth: Int, windowHeight: Int) {
        Thread({ run(surface, windowWidth, windowHeight) }, "JVM Main thread").start()
    }

    private fun run(surface: Surface, width: Int, height: Int) {
        try {
            beginLog(File(sessionDir, "latestlog.txt"))
            val values = mapOf(
                RuntimePlaceholders.TOKEN_FD to tokenPipe(accessToken).toString(),
                RuntimePlaceholders.WINDOW_WIDTH to width.toString(),
                RuntimePlaceholders.WINDOW_HEIGHT to height.toString(),
            )
            spec.writeOptions(width, height)
            JREUtils.setupBridgeWindow(surface)
            CallbackBridge.nativeSetUseInputStackQueue(spec.queuedInput)

            val flags = prepareJvm(app, spec, values)
            Log.i(TAG, "plhook flags=0x${Integer.toHexString(flags)}")
            Runtime.getRuntime().addShutdownHook(Thread { closeSession() })

            openSession()
            if (JREUtils.chdir(spec.gameDir) != 0) Log.w(TAG, "chdir to ${spec.gameDir} failed")

            val argv = spec.argv.map { RuntimePlaceholders.fill(it, values) }.toTypedArray()
            Log.i(TAG, "Starting the JVM for ${spec.minecraftVersion} with ${spec.renderer}")
            val code = PlHookNative.nativeLaunchJvm(argv)
            Log.i(TAG, "JVM returned $code")
            PlHookNative.nativeWriteExit(code, 0)
        } catch (t: Throwable) {
            Log.e(TAG, "Launch failed", t)
            writeLaunchFailure(channel, t.toString())
        } finally {
            closeTokenPipe()
        }
        closeSession()
        Runtime.getRuntime().halt(0)
    }

    /**
     * Puts the token in a pipe and returns the read end's descriptor, which the boot class reads once. The JVM
     * shares this process's descriptor table, so the read end stays open until the JVM returns or the launch
     * fails; closing it then drops anything the boot class never read.
     */
    private fun tokenPipe(token: String): Int {
        val (read, write) = ParcelFileDescriptor.createPipe()
        ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(token.toByteArray(Charsets.UTF_8)) }
        tokenReadEnd = read
        return read.fd
    }

    private fun closeTokenPipe() {
        tokenReadEnd?.let { runCatching { it.close() } }
        tokenReadEnd = null
    }


    private fun openSession() {
        val startFile = spec.sessionStartFile?.let(::File)?.takeIf { it.isFile } ?: return
        val opener = runCatching {
            EntryPointAccessors.fromApplication(app, GameProcessEntryPoint::class.java).sessionOpener().orElse(null)
        }.getOrNull() ?: return
        val start = runCatching { json.decodeFromString(SessionStart.serializer(), startFile.readText()) }.getOrNull() ?: return
        val s = opener.open(sessionDir, start)
        val src = NativeFrameTimeSource.open(channel.ring)
        frames = src
        session = s
        s.attach(InGameHandle(src, File(spec.gameDir)))
        s.event(SessionEvent.RendererInit(System.nanoTime(), System.currentTimeMillis(), spec.renderer))
        Thread({ watchFirstFrame(s, src) }, "pl-first-frame").apply { isDaemon = true }.start()
    }

    private fun watchFirstFrame(s: DiagnosticsSession, src: NativeFrameTimeSource) {
        while (!closed.get()) {
            val first = src.firstFrameNanos()
            if (first != null) {
                s.event(SessionEvent.FirstFrame(first, System.currentTimeMillis()))
                s.event(SessionEvent.Note(System.nanoTime(), System.currentTimeMillis(), "engine",
                    "frame source ${RingLayout.sourceName(src.source())}, hook flags 0x${Integer.toHexString(src.hookFlags())}"))
                readCompatNote(channel)?.let { s.event(SessionEvent.Note(System.nanoTime(), System.currentTimeMillis(), "engine", it)) }
                return
            }
            Thread.sleep(50)
        }
    }

    /** Closes the in-game session once and waits up to [CLOSE_TIMEOUT_MS] for its folder to be complete. */
    private fun closeSession() {
        if (!closed.compareAndSet(false, true)) return
        val s = session ?: return
        val record = channel.exitFile.takeIf { it.isFile }?.readText()?.let(ExitClassifier::parse)
        val exit = ExitClassifier.classify(record, readLaunchFailure(channel), null, false, DeathHint.NONE, null, System.currentTimeMillis())
        runCatching {
            s.close(exit)
            runBlocking { withTimeoutOrNull(CLOSE_TIMEOUT_MS) { s.awaitClosed() } }
            SessionScrubber.forLaunch(spec.argv, accessToken).scrubDir(sessionDir)
            channel.sessionClosed.writeText(exit.reason.name)
        }.onFailure { Log.e(TAG, "Closing the session failed", it) }
        frames?.close()
    }

    private class InGameHandle(override val frames: FrameTimeSource, override val gameDir: File) : GameHandle {
        private val done = CompletableDeferred<ExitInfo>()
        override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
        override suspend fun awaitExit(): ExitInfo = done.await()
        override fun stop() {
            PlHookNative.nativeWriteExit(0, 0)
            Runtime.getRuntime().exit(0)
        }
    }

    companion object {
        private const val TAG = "PlGame"
        const val CLOSE_TIMEOUT_MS = 3_000L
        const val LAUNCH_FAILED_FILE = "launch-failed"
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Sets the environment and library path, loads the renderer (if any) and the JVM's libraries, installs the
         * engine's exit hooks and then libplhook's. Returns libplhook's hook flags.
         */
        fun prepareJvm(app: Application, spec: GameLaunchSpec, values: Map<String, String>): Int {
            val channel = GameChannel(File(spec.channelDir))
            for ((k, v) in spec.env) Os.setenv(k, RuntimePlaceholders.fill(v, values), true)
            Os.setenv("DALVIK_APPLICATION", Tools.jObjectToString(app), true)
            Os.setenv("DALVIK_JAVAVM", Tools.getJavaVMPointer().toString(), true)
            JREUtils.setLdLibraryPath(spec.jvmLibDir + ":" + spec.ldLibraryPath)
            if (spec.rendererLibrary.isNotEmpty()) {
                val lib = spec.rendererLibrary
                if (!JREUtils.dlopen(lib) && !JREUtils.dlopen(File(spec.nativeLibDir, lib).absolutePath)) {
                    throw IllegalStateException("Could not load the renderer library $lib")
                }
            }
            loadJvmLibraries(spec)
            JREUtils.setupExitMethod(app)
            ignoreCompatLibs(app, spec)
            PlHookNative.nativeInitShadowhook()
            JREUtils.initializeHooks()
            return PlHookNative.nativeInstall(
                channel.ring.absolutePath,
                File(spec.sessionDir, CrashArtifacts.NATIVE_CRASH_FILE).absolutePath,
                channel.exitFile.absolutePath,
            )
        }

        private fun ignoreCompatLibs(app: Application, spec: GameLaunchSpec) {
            val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
            if (pageSize <= 4096) return
            val dirs = listOf(File(spec.runtimeHome), File(app.filesDir, "engine"), File(spec.nativeLibDir))
            val libs = CompatLibs.find(dirs, pageSize)
            libs.forEach { PlHookNative.nativeIgnoreCaller(CompatLibs.ignoreName(it)) }
            Log.i(TAG, "${libs.size} libraries load in 16 KB compat mode; hooks skip them")
            runCatching { GameChannel(File(spec.channelDir)).compatLibs.writeText(libs.joinToString("\n") { CompatLibs.ignoreName(it) }) }
        }

        /** A session note naming the libraries the hooks skip, or null when none were skipped. */
        fun readCompatNote(channel: GameChannel): String? {
            val names = channel.compatLibs.takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }.orEmpty()
            if (names.isEmpty()) return null
            return "${names.size} libraries load in 16 KB page-size compat mode and are not hooked " +
                "(frames or exit codes from them can be missed): ${names.joinToString(", ")}"
        }

        private fun loadJvmLibraries(spec: GameLaunchSpec) {
            val libDir = RuntimeManager.runtimeLibDir(File(spec.runtimeHome))
            fun open(path: File) = JREUtils.dlopen(path.absolutePath)
            open(File(libDir, "jli/libjli.so"))
            if (!open(File(spec.jvmLibDir, "libjvm.so"))) throw IllegalStateException("Could not load libjvm.so from ${spec.jvmLibDir}")
            // The Java 8 runtime has no FreeType, which AWT's font manager links against; LWJGL's build has the same soname and API.
            if (!File(libDir, "libfreetype.so").isFile) {
                spec.ldLibraryPath.split(':').map { File(it, "libfreetype.so") }.firstOrNull { it.isFile }?.let(::open)
            }
            for (name in listOf("libverify.so", "libjava.so", "libnet.so", "libnio.so", "libawt.so", "libawt_headless.so", "libfreetype.so", "libfontmanager.so")) {
                open(File(libDir, name))
            }
            libDir.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.forEach { open(it) }
            open(File(spec.nativeLibDir, "libopenal.so"))
        }

        /**
         * The native logger opens the file without O_CREAT, so it must exist first. Its natives are in libpojavexec,
         * which nothing else has loaded yet in the installer process.
         */
        fun beginLog(file: File) {
            System.loadLibrary("pojavexec")
            file.parentFile?.mkdirs()
            file.createNewFile()
            Logger.begin(file.absolutePath)
        }

        fun writeLaunchFailure(channel: GameChannel, message: String) {
            runCatching { File(channel.dir, LAUNCH_FAILED_FILE).writeText(message) }
        }

        fun readLaunchFailure(channel: GameChannel): String? =
            File(channel.dir, LAUNCH_FAILED_FILE).takeIf { it.isFile }?.readText()?.ifBlank { "Launch failed" }
    }
}

