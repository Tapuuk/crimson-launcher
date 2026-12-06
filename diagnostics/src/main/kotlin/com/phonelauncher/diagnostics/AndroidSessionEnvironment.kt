package com.phonelauncher.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.FileObserver
import android.os.PowerManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidSessionEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
    private val paths: LauncherPaths,
) : SessionEnvironment {
    override val clock: DiagnosticsClock = DiagnosticsClock.System

    override fun openProbe(): PerfProbe = AndroidPerfProbe(context, Process.myPid())

    override fun watchSignals(sink: (SessionEvent) -> Unit): AutoCloseable = AndroidSignals(context, clock, sink)

    override fun installAgentJar(): File? = runCatching {
        val dir = File(paths.root, "agent").apply { mkdirs() }
        val target = File(dir, "stats-agent.jar")
        val tmp = File(dir, "stats-agent.jar.tmp")
        context.assets.open(SessionFiles.AGENT_ASSET).use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target))
        }
        target
    }.getOrNull()

    override fun myPid(): Int = Process.myPid()

    override fun dumpLogcat(target: File): Boolean = runCatching {
        // No pid filter: the launcher-side session also dumps logcat when the game died, and needs the game's lines.
        val process = ProcessBuilder("logcat", "-d", "-t", LOGCAT_LINES.toString())
            .redirectErrorStream(true)
            .redirectOutput(target)
            .start()
        if (!process.waitFor(LOGCAT_TIMEOUT_S, TimeUnit.SECONDS)) {
            process.destroy()
            false
        } else {
            process.exitValue() == 0
        }
    }.getOrDefault(false)

    private companion object {
        const val LOGCAT_TIMEOUT_S = 5L
        const val LOGCAT_LINES = 6000
    }
}

/**
 * Samples the process given by [pid]. The game JVM runs inside the app's :game process, so the
 * recorder samples its own pid and must itself run in :game.
 */
internal class AndroidPerfProbe(private val context: Context, pid: Int) : PerfProbe {
    private val files = SysFiles()
    private val statusPath = "/proc/$pid/status"
    private val statPath = "/proc/$pid/stat"
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val memInfo = ActivityManager.MemoryInfo()
    private val clockTicksPerSecond = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L).takeIf { it > 0 } ?: 100L
    private val cpuFreqPaths = (files.readText("/sys/devices/system/cpu/present")?.let(ProcParse::cpuList)
        ?.takeIf { it.isNotEmpty() } ?: (0 until Runtime.getRuntime().availableProcessors()).toList())
        .map { "/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq" }
    private val gpu: GpuSource? = GpuSource.find(files)
    private val twoLongs = LongArray(2)

    private var lastCpuTicks = -1L
    private var lastCpuNanos = 0L
    private var sampleIndex = 0L
    private var pssKb: Long? = null
    private var headroom: Double? = null

    @Volatile private var batteryPct: Int? = null
    @Volatile private var batteryTempC: Double? = null
    @Volatile private var charging: Boolean? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = readBattery(intent)
    }

    init {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(batteryReceiver, filter)
            }
        }.getOrNull()
        sticky?.let(::readBattery)
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        batteryTempC = if (temp != Int.MIN_VALUE) temp / 10.0 else null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        charging = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
            -1 -> null
            else -> false
        }
    }

    override fun sample(monoNanos: Long): PerfSample {
        val status = files.readText(statusPath)
        val mem = runCatching { activityManager?.getMemoryInfo(memInfo); activityManager != null }.getOrDefault(false)

        // Debug.getPss walks the whole address space; once every 10 s keeps it cheap.
        if (sampleIndex % PSS_EVERY == 0L) pssKb = runCatching { Debug.getPss() }.getOrNull()?.takeIf { it > 0 }
        // getThermalHeadroom returns NaN when polled more than about once a second.
        if (Build.VERSION.SDK_INT >= 30 && sampleIndex % HEADROOM_EVERY == 0L) {
            headroom = runCatching { powerManager?.getThermalHeadroom(0)?.toDouble() }.getOrNull()?.takeIf { !it.isNaN() }
        }
        sampleIndex++

        return PerfSample(
            monoNanos = monoNanos,
            rssKb = status?.let { ProcParse.statusField(it, "VmRSS") },
            pssKb = pssKb,
            availMemBytes = if (mem) memInfo.availMem else null,
            lowMemory = if (mem) memInfo.lowMemory else null,
            heapUsedBytes = null,
            heapCommittedBytes = null,
            heapMaxBytes = null,
            gcCount = null,
            gcTimeMs = null,
            threadCount = status?.let { ProcParse.statusField(it, "Threads") }?.toInt(),
            processCpuPct = cpuPct(monoNanos),
            cpuFreqKhz = cpuFreqPaths.map { files.readLong(it) },
            batteryPct = batteryPct,
            batteryTempC = batteryTempC,
            charging = charging,
            thermalStatus = if (Build.VERSION.SDK_INT >= 29) runCatching { powerManager?.currentThermalStatus }.getOrNull() else null,
            thermalHeadroom = headroom,
            gpuBusyPct = gpu?.read(files, twoLongs),
        )
    }

    /** 100 means one core fully busy, as in top; a multi-threaded game can go above 100. */
    private fun cpuPct(monoNanos: Long): Double? {
        val ticks = files.readText(statPath)?.let(ProcParse::cpuTicks) ?: return null
        val prevTicks = lastCpuTicks
        val prevNanos = lastCpuNanos
        lastCpuTicks = ticks
        lastCpuNanos = monoNanos
        if (prevTicks < 0 || monoNanos <= prevNanos) return null
        val cpuSeconds = (ticks - prevTicks).toDouble() / clockTicksPerSecond
        return cpuSeconds / ((monoNanos - prevNanos) / 1e9) * 100.0
    }

    override fun close() {
        runCatching { context.unregisterReceiver(batteryReceiver) }
    }

    private companion object {
        const val PSS_EVERY = 20L
        const val HEADROOM_EVERY = 2L
    }
}

/** GPU load files that some kernels expose to apps. Most phones block all of them. */
// TODO(device-test): the Mali sources and their value range are untested on a phone.
internal sealed class GpuSource(val path: String) {
    abstract fun read(files: SysFiles, scratch: LongArray): Double?

    /** A file holding a percentage like "37 %" or "37". */
    class Percent(path: String) : GpuSource(path) {
        override fun read(files: SysFiles, scratch: LongArray): Double? =
            files.readLong(path)?.toDouble()?.takeIf { it in 0.0..100.0 }
    }

    /** Adreno gpubusy: "<busy> <total>" over the last window. */
    class BusyTotal(path: String) : GpuSource(path) {
        override fun read(files: SysFiles, scratch: LongArray): Double? {
            if (!files.readTwoLongs(path, scratch)) return null
            return if (scratch[1] > 0) scratch[0] * 100.0 / scratch[1] else 0.0
        }
    }

    companion object {
        private val CANDIDATES = listOf(
            Percent("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"),
            BusyTotal("/sys/class/kgsl/kgsl-3d0/gpubusy"),
            Percent("/sys/kernel/gpu/gpu_busy"),
            Percent("/sys/class/misc/mali0/device/utilization"),
            Percent("/sys/devices/platform/mali.0/utilization"),
        )

        fun find(files: SysFiles): GpuSource? {
            val scratch = LongArray(2)
            return CANDIDATES.firstOrNull { files.exists(it.path) && it.read(files, scratch) != null }
        }
    }
}

/**
 * Trim-memory, low-memory, thermal and foreground/background changes as session events.
 * Foreground means at least one activity of this process is started. An activity that was already
 * started before [AndroidSignals] existed isn't counted, so its stop alone flips to background;
 * the :game process has a single activity, so that is the right answer there.
 */
internal class AndroidSignals(
    private val context: Context,
    private val clock: DiagnosticsClock,
    private val sink: (SessionEvent) -> Unit,
) : AutoCloseable {
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val application = context.applicationContext as? Application
    private var thermalListener: Any? = null
    private var startedActivities = 0
    private var foreground: Boolean? = null

    private val callbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = sink(SessionEvent.TrimMemory(clock.monoNanos(), clock.wallMs(), level))

        override fun onLowMemory() {
            val info = ActivityManager.MemoryInfo()
            val avail = runCatching { activityManager?.getMemoryInfo(info); info.availMem }.getOrDefault(-1L)
            sink(SessionEvent.LowMemory(clock.monoNanos(), clock.wallMs(), avail))
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            startedActivities++
            if (foreground != true) {
                foreground = true
                sink(SessionEvent.AppForeground(clock.monoNanos(), clock.wallMs()))
            }
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities = maxOf(0, startedActivities - 1)
            if (startedActivities == 0 && !activity.isChangingConfigurations && foreground != false) {
                foreground = false
                sink(SessionEvent.AppBackground(clock.monoNanos(), clock.wallMs()))
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    init {
        context.registerComponentCallbacks(callbacks)
        application?.registerActivityLifecycleCallbacks(activityCallbacks)
        if (Build.VERSION.SDK_INT >= 29 && powerManager != null) {
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                sink(SessionEvent.ThermalStatus(clock.monoNanos(), clock.wallMs(), status))
            }
            runCatching { powerManager.addThermalStatusListener(context.mainExecutor, listener) }
                .onSuccess { thermalListener = listener }
        }
    }

    override fun close() {
        runCatching { context.unregisterComponentCallbacks(callbacks) }
        runCatching { application?.unregisterActivityLifecycleCallbacks(activityCallbacks) }
        if (Build.VERSION.SDK_INT >= 29) {
            (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let { l ->
                runCatching { powerManager?.removeThermalStatusListener(l) }
            }
        }
    }
}

@Singleton
class AndroidStoreEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
) : StoreEnvironment {
    override fun isOurProcess(pid: Int): Boolean {
        if (pid <= 0) return false
        if (pid == Process.myPid()) return true
        val cmdline = runCatching { File("/proc/$pid/cmdline").readBytes() }.getOrNull() ?: return false
        val name = String(cmdline, Charsets.UTF_8).substringBefore('\u0000')
        val pkg = context.packageName
        return name == pkg || name.startsWith("$pkg:")
    }

    @Suppress("DEPRECATION")
    override fun watch(dirs: List<File>, onChange: (dir: File, name: String?) -> Unit): AutoCloseable {
        val observers = dirs.map { dir ->
            object : FileObserver(dir.path, WATCH_MASK) {
                override fun onEvent(event: Int, path: String?) = onChange(dir, path)
            }.also { it.startWatching() }
        }
        return AutoCloseable { observers.forEach { it.stopWatching() } }
    }

    private companion object {
        const val WATCH_MASK = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or FileObserver.DELETE_SELF
    }
}
