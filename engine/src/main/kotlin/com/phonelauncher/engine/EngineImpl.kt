package com.phonelauncher.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.system.Os
import android.util.Log
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameLogText
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.ProfileMismatchException
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.NoMatchingRuntimeException
import com.phonelauncher.core.model.RuntimeDownload
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.engine.exit.CrashArtifacts
import com.phonelauncher.engine.exit.DeathHint
import com.phonelauncher.engine.exit.ExitClassifier
import com.phonelauncher.engine.exit.SessionScrubber
import com.phonelauncher.engine.frames.RingLayout
import com.phonelauncher.engine.frames.NativeFrameTimeSource
import com.phonelauncher.engine.game.GameActivity
import com.phonelauncher.engine.game.GameRunner
import com.phonelauncher.engine.game.GameService
import com.phonelauncher.engine.game.GameSessionOpener
import com.phonelauncher.engine.game.InstallerService
import com.phonelauncher.engine.launch.EngineDirs
import com.phonelauncher.engine.launch.ForgeFmlConfig
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameEnv
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.gameoptions.GameOptionKeys
import com.phonelauncher.engine.launch.GraphicsApiMapping
import com.phonelauncher.engine.launch.HostFacts
import com.phonelauncher.engine.launch.LaunchArgs
import com.phonelauncher.engine.launch.MaxFpsOption
import com.phonelauncher.engine.renderer.EngineRenderer
import com.phonelauncher.engine.renderer.RendererCatalogParser
import com.phonelauncher.engine.runtime.RuntimeManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.Optional
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The engine behind [Engine]. The game runs in the `:game` process (GameActivity + GameService); this side
 * prepares everything, writes `launch.json` to a channel folder, and watches the process.
 *
 * How the launcher learns the game ended: it binds GameService and links to the binder's death. On death it
 * reads `<channel>/exit`, written exactly once by the game process from the native exit() hook (exit code),
 * the crash handler (signal) or after launchJVM returns. With no exit file it falls back to
 * `stop()` having been called, then ActivityManager's historical exit reasons (API 30+), then KILLED_BY_SYSTEM.
 * Native crashes also leave `<session dir>/native-crash.txt` with the signal and a backtrace, and JVM fatal
 * errors leave `hs_err_pid*.log` there.
 *
 * Diagnostics: when a [GameSessionOpener] is bound, recording happens inside `:game` in [DiagnosticsSession.dir],
 * and the [session] passed to [launch] is only closed here if the game process died before closing its own.
 * Otherwise this process attaches [session] and drains the frame ring.
 */
@Singleton
class EngineImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val paths: LauncherPaths,
    http: OkHttpClient,
    private val deviceStore: Optional<DeviceProfileStore>,
    private val mods: Optional<ModInstaller>,
    private val gameSessionOpener: Optional<GameSessionOpener>,
) : Engine {
    private val files = EngineFiles(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val runtimeManager = RuntimeManager(
        runtimesDir = paths.runtimesDir,
        downloadDir = File(paths.cacheDir, "runtime-downloads"),
        nativeLibDir = files.nativeLibDir,
        http = http,
        abi = files.abi,
        io = Dispatchers.IO,
    )

    private val catalog: List<EngineRenderer> by lazy {
        RendererCatalogParser.parse(context.assets.open(RendererCatalogParser.ASSET).bufferedReader().use { it.readText() }, files.abi)
    }
    private val graphicsMapping: GraphicsApiMapping by lazy {
        GraphicsApiMapping.parse(context.assets.open(GraphicsApiMapping.ASSET).bufferedReader().use { it.readText() })
    }

    override fun renderers(): List<RendererCapability> = catalog.map { it.capability }

    override fun runtimes(): List<JavaRuntime> = runtimeManager.installed()

    /** The runtime used for [javaMajorVersion] (8, 17, 21 or 25), downloaded on first launch; null when none fits. */
    override fun runtimeFor(javaMajorVersion: Int): JavaRuntime? =
        try {
            runtimeManager.runtimeFor(javaMajorVersion)
        } catch (_: NoMatchingRuntimeException) {
            null
        }

    suspend fun ensureRuntime(major: Int, onProgress: (Long, Long) -> Unit): JavaRuntime = runtimeManager.ensureRuntime(major, onProgress)

    override fun runtimeDownloads(): List<RuntimeDownload> = runtimeManager.archives().map { RuntimeDownload(it.major, it.sizeBytes) }

    override suspend fun installRuntime(major: Int, onProgress: (downloaded: Long, total: Long) -> Unit): JavaRuntime =
        runtimeManager.ensureRuntime(major, onProgress)

    override val runtimesBusy: StateFlow<Boolean> get() = runtimeManager.busy

    override suspend fun removeRuntime(major: Int): Boolean =
        runtimeManager.remove(major) { activeChannels.isNotEmpty() || gameProcessAlive() }

    /** Also true for a game left running by an earlier launcher process, which [activeChannels] doesn't know about. */
    private fun gameProcessAlive(): Boolean {
        val name = context.packageName + ":game"
        return context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName == name }
    }

    private val activeChannels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val activeHandles = java.util.concurrent.ConcurrentHashMap.newKeySet<LauncherHandle>()

    override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
        val gameDir = paths.gameDir(instance.id)
        val channel = GameChannel(File(paths.cacheDir, "engine-launch/${System.currentTimeMillis()}"))
        val inGameRecorder = gameSessionOpener.isPresent
        val handle = LauncherHandle(channel, gameDir, session, inGameRecorder)
        val spec = try {
            withContext(Dispatchers.IO) {
                stopPreviousGame()
                activeChannels += channel.dir.absolutePath
                sweepChannels()
            }
            withContext(Dispatchers.IO) { prepare(instance, config, account, session, channel, gameDir, inGameRecorder) }
        } catch (e: Exception) {
            if (e !is kotlinx.coroutines.CancellationException) Log.e(TAG, "Launch preparation failed", e)
            handle.discard()
            throw e
        }
        try {
            handle.start(spec, if (account.isOffline) "0" else account.accessToken)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                handle.failBeforeStart("The launch was cancelled")
                throw t
            }
            Log.e(TAG, "Game start failed", t)
            handle.failBeforeStart(t.message ?: t.toString())
        }
        return handle
    }

    /**
     * One game process at a time: the JVM can't restart inside it. Stops this launcher's running games, kills a
     * game process left from an earlier launcher process, and drops game tasks Android would otherwise restore.
     */
    private suspend fun stopPreviousGame() {
        activeHandles.toList().forEach { it.stop() }
        val am = context.getSystemService(ActivityManager::class.java)
        val name = context.packageName + ":game"
        repeat(50) {
            val stale = am.runningAppProcesses.orEmpty().filter { it.processName == name }
            if (stale.isEmpty()) {
                finishGameTasks()
                return
            }
            stale.forEach { Process.killProcess(it.pid) }
            delay(100)
        }
        Log.w(TAG, "A previous game process is still running")
        finishGameTasks()
    }

    private fun finishGameTasks() {
        val am = context.getSystemService(ActivityManager::class.java)
        for (task in am.appTasks.orEmpty()) {
            runCatching {
                val info = task.taskInfo ?: return@runCatching
                val component = info.baseIntent?.component ?: info.baseActivity
                if (component?.className == GameActivity::class.java.name) task.finishAndRemoveTask()
            }
        }
    }

    /** Deletes launch and installer channels that no running launch owns: frame rings, specs, hs_err logs. */
    private fun sweepChannels() {
        for (parent in listOf("engine-launch", "engine-installer")) {
            File(paths.cacheDir, parent).listFiles().orEmpty()
                .filter { it.absolutePath !in activeChannels }
                .forEach { it.deleteRecursively() }
        }
    }

    private suspend fun prepare(
        instance: Instance,
        config: LaunchConfig,
        account: Account,
        session: DiagnosticsSession,
        channel: GameChannel,
        gameDir: File,
        inGameRecorder: Boolean,
    ): GameLaunchSpec {
        paths.ensureCreated()
        gameDir.mkdirs()
        channel.dir.mkdirs()
        session.dir.mkdirs()
        files.ensure(paths.root)

        val profileFile = File(File(paths.instancesDir, instance.id), LaunchProfile.FILE_NAME)
        val profile = json.decodeFromString(LaunchProfile.serializer(), profileFile.readText())
        if (!profile.matches(instance)) throw ProfileMismatchException(profile.minecraftVersion, profile.loader)
        val renderer = catalog.firstOrNull { it.id == config.renderer }
            ?: error("Renderer ${config.renderer} is not in this build; shipped: ${catalog.map { it.id }}")
        if (!renderer.runs(profile.minecraftVersion)) {
            error("${renderer.capability.displayName} needs Minecraft ${renderer.capability.minecraft}, this is ${profile.minecraftVersion}")
        }
        val runtime = runtimeManager.ensureRuntime(runtimeMajor(instance, profile.javaMajorVersion))
        val pick = LaunchArgs.pickLwjgl(profile)
        files.ensureLwjgl(pick.version)
        val dirs = engineDirs(runtime, gameDir, session.dir, files.lwjglNatives(pick.version), channel.dir)
        val argv = LaunchArgs.build(profile, account, config, renderer, dirs, hostFacts(), session.jvmArgs, instance.settings.joinOnLaunch) +
            graphicsMapping.argsFor(renderer.graphicsApi, profile.minecraftVersion)
        val env = GameEnv.build(dirs, renderer, config, Os.getenv("PATH"))
        if (renderer.glLibrary == "libmobileglues.so") {
            val mg = GameEnv.mobileGluesDir(dirs).apply { mkdirs() }
            File(mg, "config.json").writeText(GameEnv.mobileGluesConfig(config))
        }
        val maxFpsMarker = File(File(paths.instancesDir, instance.id), MAX_FPS_MARKER)
        val maxFps = MaxFpsOption.prepare(maxFpsMarker, File(gameDir, "options.txt"), config.display.maxFps, profile.minecraftVersion)
        ForgeFmlConfig.prepare(gameDir, profile.loader, profile.minecraftVersion)
        val options = graphicsMapping.entryFor(renderer.graphicsApi, profile.minecraftVersion)?.let { mapOf(it) }.orEmpty()

        check(NativeFrameTimeSource.create(channel.ring, FrameTimeSource.RING_CAPACITY).let { it.close(); true })
        val startFile = if (inGameRecorder) writeSessionStart(instance, config, session, runtime.majorVersion) else null

        return GameLaunchSpec(
            instanceId = instance.id,
            minecraftVersion = profile.minecraftVersion,
            renderer = renderer.id,
            rendererLibrary = renderer.glLibrary,
            eglLibrary = renderer.eglLibrary,
            argv = argv,
            env = env,
            runtimeHome = runtime.homeDir,
            jvmLibDir = GameEnv.jvmLibDir(File(runtime.homeDir)).absolutePath,
            ldLibraryPath = GameEnv.ldLibraryPath(dirs),
            nativeLibDir = files.nativeLibDir.absolutePath,
            gameDir = gameDir.absolutePath,
            sessionDir = session.dir.absolutePath,
            channelDir = channel.dir.absolutePath,
            options = options,
            optionsIfMissing = GameOptionKeys.promptSkips(profile.minecraftVersion),
            sessionStartFile = startFile?.absolutePath,
            scaleFactor = config.display.resolutionScale.coerceIn(MIN_SCALE, 1f),
            display = config.display,
            controlsLayout = instance.settings.controlsLayout,
            queuedInput = pick.queuesInput,
        ).withMaxFps(maxFps, maxFpsMarker).also { it.write() }
    }

    private suspend fun writeSessionStart(instance: Instance, config: LaunchConfig, session: DiagnosticsSession, runtimeMajor: Int): File? {
        val device = deviceStore.orElse(null)?.load() ?: return null
        val installed = runCatching { mods.orElse(null)?.installed(instance) }.getOrNull().orEmpty()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "unknown"
        val start = SessionStart(instance, device, config, installed, version, runtimeMajor)
        return File(session.dir, SESSION_START_FILE).apply { writeText(json.encodeToString(SessionStart.serializer(), start)) }
    }

    private fun engineDirs(runtime: JavaRuntime, gameDir: File, sessionDir: File, lwjglNatives: File, channelDir: File) = EngineDirs(
        runtimeHome = File(runtime.homeDir),
        runtimeMajor = runtime.majorVersion,
        nativeLibDir = files.nativeLibDir,
        lwjglNativesDir = lwjglNatives,
        componentsDir = files.components,
        homeDir = files.home,
        gameDir = gameDir,
        libraryDir = paths.librariesDir,
        cacheDir = File(paths.cacheDir, "jvm-tmp").apply { mkdirs() },
        sessionDir = sessionDir,
        resolvConf = files.resolvConf,
        errorDir = channelDir,
        abi = files.abi,
    )

    private fun hostFacts() = HostFacts(
        osRelease = Build.VERSION.RELEASE,
        timezone = TimeZone.getDefault().id,
        language = Locale.getDefault().language,
        processors = Runtime.getRuntime().availableProcessors(),
        launcherName = LAUNCHER_NAME,
        launcherVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0",
    )

    override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit): Result<Unit> = runCatching {
        require(instance.loader == Loader.FORGE || instance.loader == Loader.NEOFORGE) { "${instance.loader} has no installer jar" }
        val channel = GameChannel(File(paths.cacheDir, "engine-installer/${System.currentTimeMillis()}"))
        activeChannels += channel.dir.absolutePath
        try {
            val spec = withContext(Dispatchers.IO) {
                paths.ensureCreated()
                channel.dir.mkdirs()
                files.ensure(paths.root)
                val major = instance.settings.runtimeOverride ?: vanillaJavaMajor(instance.minecraftVersion) ?: 8
                val runtime = runtimeManager.ensureRuntime(maxOf(major, 8))
                val dirs = engineDirs(runtime, paths.root, channel.dir, files.lwjglNatives(com.phonelauncher.engine.launch.LwjglVersion.V3_3_3), channel.dir)
                val argv = mutableListOf("java")
                argv += LaunchArgs.overridableDefaults(dirs, hostFacts())
                argv += "-Xms256M"
                argv += "-Xmx1024M"
                argv += "-XX:ErrorFile=${channel.dir.absolutePath}/hs_err_pid%p.log"
                argv += LaunchArgs.cacioArgs(files.components, runtime.majorVersion == 8)
                if (instance.loader == Loader.FORGE) {
                    argv += "-javaagent:${File(files.components, "forge_installer/forge_installer.jar").absolutePath}"
                }
                argv += listOf("-jar", installerJar.absolutePath)
                if (instance.loader == Loader.NEOFORGE) argv += listOf("--install-client", paths.root.absolutePath)
                GameLaunchSpec(
                    instanceId = instance.id,
                    minecraftVersion = instance.minecraftVersion,
                    renderer = com.phonelauncher.core.model.RendererId("none"),
                    rendererLibrary = "",
                    eglLibrary = "",
                    argv = argv,
                    env = GameEnv.build(dirs, null, null, Os.getenv("PATH")),
                    runtimeHome = runtime.homeDir,
                    jvmLibDir = GameEnv.jvmLibDir(File(runtime.homeDir)).absolutePath,
                    ldLibraryPath = GameEnv.ldLibraryPath(dirs),
                    nativeLibDir = files.nativeLibDir.absolutePath,
                    gameDir = paths.root.absolutePath,
                    sessionDir = channel.dir.absolutePath,
                    channelDir = channel.dir.absolutePath,
                ).also { it.write() }
            }
            onLog("Running the ${instance.loader.name.lowercase()} installer on Java ${spec.runtimeHome.substringAfterLast('/')}")
            val exit = runInstallerProcess(channel, onLog)
            val failure = GameRunner.readLaunchFailure(channel)
            when {
                failure != null -> error("The installer could not start: $failure")
                exit.signal != null -> error("The installer crashed (${ExitClassifier.signalName(exit.signal)})")
                exit.exitCode == FORGE_AGENT_TIMEOUT -> error(
                    "The Forge installer's window was not handled within 30 s (exit 17), so nothing was installed. " +
                        "This installer version may not be supported.",
                )
                exit.exitCode != 0 -> error("The installer exited with code ${exit.exitCode}")
            }
            Unit
        } finally {
            activeChannels -= channel.dir.absolutePath
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { channel.dir.deleteRecursively() }
        }
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }

    /** javaVersion.majorVersion from the vanilla version JSON the loader installs on top of, or null. */
    private fun vanillaJavaMajor(minecraftVersion: String): Int? = runCatching {
        val file = File(File(paths.versionsDir, minecraftVersion), "$minecraftVersion.json")
        json.parseToJsonElement(file.readText()).jsonObject["javaVersion"]?.jsonObject?.get("majorVersion")?.jsonPrimitive?.int
    }.getOrNull()

    /** Waits for the installer process to end; cancelling, or [INSTALLER_TIMEOUT_MS] passing, kills it. */
    private suspend fun runInstallerProcess(channel: GameChannel, onLog: (String) -> Unit): com.phonelauncher.engine.exit.ExitRecord {
        val died = CompletableDeferred<Unit>()
        val conn = DeathWatch { _ -> died.complete(Unit) }
        val intent = Intent(context, InstallerService::class.java)
            .putExtra(InstallerService.EXTRA_CHANNEL_DIR, channel.dir.absolutePath)
        check(context.bindService(intent, conn, Context.BIND_AUTO_CREATE)) { "Could not start the installer process" }
        val tail = scope.launch(Dispatchers.IO) { tailLog(channel.log, onLog) { died.isCompleted } }
        var timedOut = false
        try {
            if (withTimeoutOrNull(INSTALLER_TIMEOUT_MS) { died.await() } == null) {
                timedOut = true
                killInstaller(conn)
                withTimeoutOrNull(10_000) { died.await() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            killInstaller(conn)
            throw e
        } finally {
            runCatching { context.unbindService(conn) }
            died.complete(Unit)
        }
        tail.join()
        if (timedOut) error("The installer did not finish within ${INSTALLER_TIMEOUT_MS / 60_000} min and was stopped")
        return channel.exitFile.takeIf { it.isFile }?.readText()?.let(ExitClassifier::parse)
            ?: com.phonelauncher.engine.exit.ExitRecord(null, ExitClassifier.SIGKILL)
    }

    private fun killInstaller(conn: DeathWatch) {
        val pid = conn.pid.takeIf { it > 0 } ?: context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .firstOrNull { it.processName == context.packageName + ":installer" }?.pid ?: return
        if (pid != Process.myPid()) Process.killProcess(pid)
    }

    private suspend fun tailLog(file: File, onLog: (String) -> Unit, finished: () -> Boolean) {
        var offset = 0L
        val pending = StringBuilder()
        while (true) {
            val done = finished()
            if (file.isFile && file.length() > offset) {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    val bytes = ByteArray((file.length() - offset).toInt())
                    raf.readFully(bytes)
                    offset += bytes.size
                    pending.append(String(bytes, Charsets.UTF_8))
                }
                var nl = pending.indexOf("\n")
                while (nl >= 0) {
                    onLog(pending.substring(0, nl))
                    pending.delete(0, nl + 1)
                    nl = pending.indexOf("\n")
                }
            }
            if (done) break
            delay(200)
        }
        if (pending.isNotEmpty()) onLog(pending.toString())
    }

    /** Calls [onDeath] once when the bound process dies, the connection is lost, or binding fails. */
    private class DeathWatch(private val onDeath: (diedBeforeConnect: Boolean) -> Unit) : ServiceConnection {
        private val fired = AtomicBoolean(false)
        @Volatile var pid: Int = 0
        @Volatile var binder: IBinder? = null

        /** True once connected, false when the process died or the binding failed first. */
        val connected: CompletableDeferred<Boolean> = CompletableDeferred()

        private fun fire() {
            val diedBeforeConnect = connected.complete(false)
            if (fired.compareAndSet(false, true)) onDeath(diedBeforeConnect)
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            pid = runCatching { GameService.pidOf(service) }.getOrDefault(0)
            binder = service
            try {
                service.linkToDeath({ fire() }, 0)
            } catch (_: Exception) {
                fire()
                return
            }
            connected.complete(true)
        }

        override fun onServiceDisconnected(name: ComponentName) = fire()
        override fun onBindingDied(name: ComponentName) = fire()
        override fun onNullBinding(name: ComponentName) = fire()
    }

    internal suspend fun startForTest(
        channel: GameChannel,
        gameDir: File,
        session: DiagnosticsSession,
        spec: GameLaunchSpec,
        handleScope: CoroutineScope = scope,
        openRing: (File) -> NativeFrameTimeSource? = { null },
        bindService: (ServiceConnection) -> Boolean,
    ): GameHandle {
        val handle = LauncherHandle(channel, gameDir, session, inGameRecorder = false, handleScope = handleScope, openRing = openRing, bindService = bindService)
        handle.start(spec, "0")
        return handle
    }

    private inner class LauncherHandle(
        private val channel: GameChannel,
        override val gameDir: File,
        private val session: DiagnosticsSession,
        private val inGameRecorder: Boolean,
        private val handleScope: CoroutineScope = scope,
        private val openRing: (File) -> NativeFrameTimeSource? = NativeFrameTimeSource::open,
        private val bindService: (ServiceConnection) -> Boolean = { conn ->
            context.bindService(Intent(context, GameService::class.java), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        },
    ) : GameHandle {
        private val stateFlow = MutableStateFlow<GameState>(GameState.Preparing)
        override val state: StateFlow<GameState> = stateFlow
        private val exitDeferred = CompletableDeferred<ExitInfo>()
        private val stopRequested = AtomicBoolean(false)
        private val stoppedHung = AtomicBoolean(false)
        @Volatile private var noFirstFrame: String? = null
        @Volatile private var startFailure: String? = null
        @Volatile private var ring: NativeFrameTimeSource? = null
        @Volatile private var watch: DeathWatch? = null
        @Volatile private var scrubber: SessionScrubber = SessionScrubber(emptyMap())
        // Whole seconds: before Android 9, File.lastModified() drops the milliseconds, so a file the game wrote in
        // its first second would look older than the launch.
        private val createdAtEpochMs = System.currentTimeMillis() / 1000 * 1000

        override val frames: FrameTimeSource = object : FrameTimeSource {
            override val capacity: Int get() = ring?.capacity ?: FrameTimeSource.RING_CAPACITY
            override fun drain(out: LongArray): Int = if (inGameRecorder) 0 else ring?.drain(out) ?: 0
            override fun droppedCount(): Long = ring?.droppedCount() ?: 0
            override fun publishHeap(usedBytes: Long, maxBytes: Long) { ring?.publishHeap(usedBytes, maxBytes) }
        }

        override suspend fun awaitExit(): ExitInfo = exitDeferred.await()

        override fun stop() {
            stopRequested.set(true)
            if (!killGame() && watch == null) finish(ExitInfo(null, null, ExitReason.USER_STOPPED, System.currentTimeMillis()))
        }

        override fun stopHung() {
            stoppedHung.set(true)
            stop()
        }

        override suspend fun dumpThreads() {
            if (exitDeferred.isCompleted) return
            dumpGameThreads(untilSettled = false)
        }

        /** Drops a handle whose game never started; the session stays open for the caller. */
        fun discard() = finish(ExitInfo(null, null, ExitReason.LAUNCH_FAILED, System.currentTimeMillis()))

        fun failBeforeStart(message: String) {
            val exit = ExitInfo(null, null, ExitReason.LAUNCH_FAILED, System.currentTimeMillis(), message)
            watch?.let { w ->
                runCatching { context.unbindService(w) }
                killGame()
            }
            runCatching { session.close(exit) }
            finish(exit)
        }

        suspend fun start(spec: GameLaunchSpec, accessToken: String) {
            activeHandles += this
            scrubber = SessionScrubber.forLaunch(spec.argv, accessToken)
            ring = openRing(channel.ring)
            stateFlow.value = GameState.Starting
            if (!inGameRecorder) session.attach(this)
            val w = DeathWatch { diedBeforeConnect ->
                if (diedBeforeConnect) startFailure = "The game process ended while starting"
                handleScope.launch { onGameDied() }
            }
            watch = w
            val bound = bindService(w)
            if (!bound) {
                failBeforeStart("Could not start the game process")
                return
            }
            when (withTimeoutOrNull(CONNECT_TIMEOUT_MS) { w.connected.await() }) {
                null -> {
                    failBeforeStart("The game process did not start within ${CONNECT_TIMEOUT_MS / 1000} s")
                    return
                }
                false -> {
                    if (startFailure == null) startFailure = "The game process ended while starting"
                    return
                }
                true -> Unit
            }
            if (stopRequested.get()) {
                killGame()
                return
            }
            val binder = w.binder
            if (binder == null || runCatching { GameService.sendToken(binder, spec.channelDir, accessToken) }.isFailure) {
                failBeforeStart("Could not hand the account to the game process")
                return
            }
            context.startActivity(
                Intent(context, GameActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra(GameActivity.EXTRA_CHANNEL_DIR, spec.channelDir),
            )
            handleScope.launch { watchFirstFrame(File(spec.sessionDir, GAME_OUTPUT)) }
        }

        /**
         * Waits for the first frame. Loading can take minutes on a slow phone with many mods, so the game is only
         * given up on when its log stays silent for [ExitClassifier.FIRST_FRAME_IDLE_MS], or after
         * [ExitClassifier.FIRST_FRAME_MAX_MS] in total.
         */
        private suspend fun watchFirstFrame(engineLog: File) {
            val startedAt = System.nanoTime()
            var lastActivity = startedAt
            var lastSize = -1L
            val gameLog = File(gameDir, "logs/latest.log")
            while (scope.isActive && !exitDeferred.isCompleted) {
                val first = ring?.firstFrameNanos()
                if (first != null) {
                    stateFlow.value = GameState.Running(first)
                    if (!inGameRecorder) noteHooks()
                    return
                }
                val now = System.nanoTime()
                val size = engineLog.length() + gameLog.length()
                if (size != lastSize) {
                    lastSize = size
                    lastActivity = now
                }
                val idleMs = (now - lastActivity) / 1_000_000
                val totalMs = (now - startedAt) / 1_000_000
                val reason = when {
                    idleMs > ExitClassifier.FIRST_FRAME_IDLE_MS -> "No frame was drawn and the game logged nothing for ${idleMs / 1000} s"
                    totalMs > ExitClassifier.FIRST_FRAME_MAX_MS -> "No frame was drawn within ${ExitClassifier.FIRST_FRAME_MAX_MS / 60_000} min"
                    else -> null
                }
                if (reason != null) {
                    dumpGameThreads()
                    if (exitDeferred.isCompleted) return
                    if (ring?.firstFrameNanos() != null) continue
                    noFirstFrame = reason
                    killGame()
                    return
                }
                delay(250)
            }
        }

        private fun noteHooks() {
            val r = ring ?: return
            val now = System.nanoTime()
            val wall = System.currentTimeMillis()
            session.event(SessionEvent.Note(now, wall, "engine",
                "frame source ${RingLayout.sourceName(r.source())}, hook flags 0x${Integer.toHexString(r.hookFlags())}"))
            GameRunner.readCompatNote(channel)?.let { session.event(SessionEvent.Note(now, wall, "engine", it)) }
        }

        /** Asks the game JVM to print its threads' stacks to the game output, so a stall shows where it stopped. */
        private suspend fun dumpGameThreads(untilSettled: Boolean = true) {
            val request = channel.threadDumpRequest
            if (!runCatching { request.createNewFile() }.getOrDefault(false)) return
            val stop = { exitDeferred.isCompleted || (untilSettled && settled()) }
            withTimeoutOrNull(THREAD_DUMP_WAIT_MS) { while (request.exists() && !stop()) delay(100) }
            if (request.delete() || stop()) return
            withTimeoutOrNull(THREAD_DUMP_WRITE_MS) { while (!stop()) delay(100) }
        }

        /** The game drew its first frame or exited, so it is no longer a game that drew nothing. */
        private fun settled(): Boolean = exitDeferred.isCompleted || ring?.firstFrameNanos() != null

        /** Kills the game process; false when its pid is not known yet. */
        private fun killGame(): Boolean {
            val pid = watch?.pid ?: 0
            if (pid <= 0 || pid == Process.myPid()) return false
            Process.killProcess(pid)
            return true
        }

        private suspend fun onGameDied() {
            val pid = watch?.pid ?: 0
            watch?.let { runCatching { context.unbindService(it) } }
            finishGameTasks()
            val record = channel.exitFile.takeIf { it.isFile }?.readText()?.let(ExitClassifier::parse)
            val (hint, hintSignal) = if (record == null) historicalHint(pid) else DeathHint.NONE to null
            val hsErr = runCatching { CrashArtifacts.collectHsErr(session.dir, listOf(channel.dir, gameDir), createdAtEpochMs, scrubber) }
                .onFailure { Log.e(TAG, "Copying hs_err logs failed", it) }.getOrDefault(emptyList())
            val exit = ExitClassifier.classify(
                record = record,
                launchFailure = GameRunner.readLaunchFailure(channel) ?: startFailure,
                noFirstFrame = noFirstFrame,
                stopRequested = stopRequested.get() || channel.stopRequest.isFile,
                hint = hint,
                hintSignal = hintSignal,
                nowEpochMs = System.currentTimeMillis(),
                jvmFatalError = hsErr.isNotEmpty(),
                nativeCrashReport = File(session.dir, CrashArtifacts.NATIVE_CRASH_FILE)
                    .takeIf { it.isFile && it.lastModified() >= createdAtEpochMs }?.let { runCatching { it.readText() }.getOrDefault("") },
            ).let { if (stoppedHung.get() && it.reason == ExitReason.USER_STOPPED) it.copy(reason = ExitReason.HUNG) else it }
            runCatching { saveCrashArtifacts(exit, record != null, hsErr) }.onFailure { Log.e(TAG, "Saving crash files failed", it) }
            if (!inGameRecorder || !channel.sessionClosed.isFile) {
                runCatching { session.close(exit) }.onFailure { Log.e(TAG, "Closing the session failed", it) }
                runCatching { withTimeoutOrNull(GameRunner.CLOSE_TIMEOUT_MS) { session.awaitClosed() } }
            }
            runCatching { scrubber.scrubDir(session.dir) }.onFailure { Log.e(TAG, "Scrubbing the session failed", it) }
            runCatching { GameLogText.rewrite(File(session.dir, GAME_OUTPUT)) }.onFailure { Log.e(TAG, "Unwrapping the game log failed", it) }
            finish(exit)
        }

        private fun saveCrashArtifacts(exit: ExitInfo, fromExitFile: Boolean, hsErr: List<File>) {
            if (exit.reason != ExitReason.NATIVE_CRASH && hsErr.isEmpty()) return
            val source = if (fromExitFile) "the game's exit record" else "Android's exit info"
            CrashArtifacts.writeNativeCrash(session.dir, exit.signal, source, hsErr.firstOrNull())
        }

        private fun finish(exit: ExitInfo) {
            if (exitDeferred.complete(exit)) {
                stateFlow.value = GameState.Exited(exit)
                ring?.close()
                activeHandles -= this
                activeChannels -= channel.dir.absolutePath
                handleScope.launch(Dispatchers.IO) { channel.dir.deleteRecursively() }
            }
        }

        private suspend fun historicalHint(pid: Int): Pair<DeathHint, Int?> {
            if (Build.VERSION.SDK_INT < 30 || pid <= 0) return DeathHint.NONE to null
            val am = context.getSystemService(ActivityManager::class.java)
            repeat(10) {
                val info = am.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull()
                if (info != null) {
                    return when (info.reason) {
                        ApplicationExitInfo.REASON_LOW_MEMORY -> DeathHint.LOW_MEMORY to null
                        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> DeathHint.USER_REQUESTED to null
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> DeathHint.NATIVE_CRASH to info.status.takeIf { it > 0 }
                        ApplicationExitInfo.REASON_SIGNALED -> DeathHint.SIGNALED to info.status
                        else -> DeathHint.OTHER to null
                    }
                }
                delay(100)
            }
            return DeathHint.NONE to null
        }
    }

    companion object {
        private const val TAG = "PlEngine"
        const val LAUNCHER_NAME = "CrimsonLauncher"
        const val SESSION_START_FILE = "session-start.json"
        const val GAME_OUTPUT = "latestlog.txt"
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val INSTALLER_TIMEOUT_MS = 20 * 60_000L
        const val MAX_FPS_MARKER = MaxFpsOption.MARKER_FILE
        const val MIN_SCALE = 0.25f
        const val THREAD_DUMP_WAIT_MS = 3_000L
        const val THREAD_DUMP_WRITE_MS = 500L

        /** The user's runtime override wins, then the instance's recorded Java version, then the launch profile's. */
        fun runtimeMajor(instance: Instance, profileMajor: Int): Int =
            instance.settings.runtimeOverride ?: instance.javaMajorVersion ?: profileMajor
        const val FORGE_AGENT_TIMEOUT = 17
    }
}
