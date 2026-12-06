package com.phonelauncher.device

import com.phonelauncher.core.model.IoDispatcher
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Display
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GpuInfo
import com.phonelauncher.core.model.VulkanInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

interface DeviceScanner {
    /** The OS build fingerprint right now, compared with the saved profile's. */
    fun buildFingerprint(): String

    /** The app build, GL driver strings and GPU driver settings, compared with the saved profile's. */
    suspend fun driverKey(): String = ""

    suspend fun scan(): DeviceProfile
}

@Singleton
class AndroidDeviceScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
) : DeviceScanner {
    private val probeGuard by lazy { VulkanProbeGuard(File(context.noBackupFilesDir, VulkanProbeGuard.FILE_NAME)) }

    override fun buildFingerprint(): String = Build.FINGERPRINT.orEmpty()

    private val keyLock = Mutex()
    @Volatile private var driverKey: String? = null

    // Read once per process: an app update restarts it, and a driver or GPU mode change is picked up on the next start.
    override suspend fun driverKey(): String = driverKey ?: keyLock.withLock {
        driverKey ?: withContext(io) {
            val app = runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                @Suppress("DEPRECATION")
                val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                "$code@${info.lastUpdateTime}"
            }.getOrDefault("")
            val gl = GlesProbe.read()?.let { "${it.vendor}/${it.renderer}/${it.version}" }.orEmpty()
            val settings = DRIVER_SETTINGS.map { key ->
                runCatching { Settings.Global.getString(context.contentResolver, key) }.getOrNull().orEmpty()
            }
            (listOf(app, gl) + settings).joinToString("|")
        }.also { driverKey = it }
    }

    override suspend fun scan(): DeviceProfile = withContext(io) {
        val gles = async { GlesProbe.read() }
        val vulkan = async { readVulkan() }
        val cpu = CpuInfoReader()
        val cores = cpu.coreCount(Runtime.getRuntime().availableProcessors())
        val freqs = cpu.maxFreqKhz(cores)
        val screen = screenSizePx()
        DeviceProfile(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeUnless { it == Build.UNKNOWN } else null,
            hardware = Build.HARDWARE.orEmpty(),
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            buildFingerprint = buildFingerprint(),
            abis = Build.SUPPORTED_ABIS.mapNotNull { Abi.fromAndroidName(it) },
            is64Bit = Process.is64Bit(),
            cpuCores = cores,
            cpuMaxFreqKhz = freqs,
            totalMemBytes = totalMemBytes(),
            gpu = gles.await()?.toGpuInfo(),
            vulkan = vulkan.await(),
            thermalHeadroomAvailable = thermalHeadroomAvailable(),
            scannedAtEpochMs = System.currentTimeMillis(),
            screenShortSidePx = screen?.let { minOf(it.x, it.y) },
            screenLongSidePx = screen?.let { maxOf(it.x, it.y) },
            sustainedPerformanceSupported = context.getSystemService(PowerManager::class.java)?.isSustainedPerformanceModeSupported == true,
        )
    }

    private fun screenSizePx(): Point? {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val mode = display.mode
        return Point(mode.physicalWidth, mode.physicalHeight).takeIf { it.x > 0 && it.y > 0 }
    }

    private fun totalMemBytes(): Long {
        val am = context.getSystemService(ActivityManager::class.java) ?: return 0L
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
    }

    private fun readVulkan(): VulkanInfo? =
        VulkanParsing.fromProbe(probeGuard.run(buildFingerprint()) { VulkanNative.probeOrNull() })
            ?: VulkanParsing.fromFeatureVersion(featureVulkanVersion())

    private fun featureVulkanVersion(): Int =
        context.packageManager.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version ?: 0

    private fun thermalHeadroomAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { !pm.getThermalHeadroom(10).isNaN() }.getOrDefault(false)
    }

    private fun GlesStrings.toGpuInfo(): GpuInfo {
        val (major, minor) = GpuParsing.glesVersion(version) ?: (2 to 0)
        return GpuInfo(
            vendor = GpuParsing.vendor(vendor, renderer),
            vendorString = vendor,
            renderer = renderer,
            glVersionString = version,
            glesMajor = major,
            glesMinor = minor,
            glExtensions = GpuParsing.extensions(extensions),
        )
    }

    private companion object {
        /** Updatable driver and ANGLE choices from Developer options, which change the driver without an OS update. */
        val DRIVER_SETTINGS = listOf(
            "updatable_driver_all_apps",
            "updatable_driver_production_opt_in_apps",
            "updatable_driver_prerelease_opt_in_apps",
            "updatable_driver_production_opt_out_apps",
            "game_driver_all_apps",
            "angle_gl_driver_all_angle",
            "angle_gl_driver_selection_pkgs",
            "angle_gl_driver_selection_values",
        )
    }
}
