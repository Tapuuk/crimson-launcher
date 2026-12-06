package com.phonelauncher.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Abi(val androidName: String, val is64Bit: Boolean) {
    ARM64_V8A("arm64-v8a", true),
    ARMEABI_V7A("armeabi-v7a", false),
    X86_64("x86_64", true),
    X86("x86", false);

    companion object {
        fun fromAndroidName(name: String): Abi? = entries.firstOrNull { it.androidName == name }
    }
}

@Serializable
enum class GpuVendor { QUALCOMM_ADRENO, ARM_MALI, IMG_POWERVR, SAMSUNG_XCLIPSE, NVIDIA, INTEL, OTHER }

@Serializable
data class GpuInfo(
    val vendor: GpuVendor,
    val vendorString: String,
    val renderer: String,
    val glVersionString: String,
    val glesMajor: Int,
    val glesMinor: Int,
    val glExtensions: List<String> = emptyList(),
)

@Serializable
data class VulkanInfo(
    val apiMajor: Int,
    val apiMinor: Int,
    val apiPatch: Int,
    val driverVersion: String,
    val deviceName: String,
    val extensions: List<String>,
    /** VkPhysicalDeviceType; null when only the version is known. */
    val deviceType: Int? = null,
    /** Device features by Vulkan name, e.g. "timelineSemaphore"; null when the probe did not read them. */
    val features: List<String>? = null,
    /** False when only the version is known, so [extensions] and [features] say nothing about the driver. */
    val detailed: Boolean = true,
) {
    /** A software driver such as SwiftShader or llvmpipe. */
    val isCpu: Boolean get() = deviceType == DEVICE_TYPE_CPU

    fun atLeast(major: Int, minor: Int): Boolean =
        apiMajor > major || (apiMajor == major && apiMinor >= minor)

    fun has(extension: String): Boolean = extension in extensions

    fun hasFeature(feature: String): Boolean = features?.contains(feature) ?: false

    companion object {
        const val EXT_DYNAMIC_RENDERING = "VK_KHR_dynamic_rendering"
        const val DEVICE_TYPE_CPU = 4
    }
}

@Serializable
data class DeviceProfile(
    val schemaVersion: Int = SCHEMA_VERSION,
    val manufacturer: String,
    val model: String,
    val socModel: String?,
    val hardware: String,
    val androidSdk: Int,
    val androidRelease: String,
    val buildFingerprint: String,
    val abis: List<Abi>,
    val is64Bit: Boolean,
    val cpuCores: Int,
    /** Max frequency per core in kHz; null where /sys is unreadable. */
    val cpuMaxFreqKhz: List<Long?>,
    val totalMemBytes: Long,
    val gpu: GpuInfo?,
    val vulkan: VulkanInfo?,
    val thermalHeadroomAvailable: Boolean,
    val scannedAtEpochMs: Long,
    /** Full screen size in pixels, the short side first; null in profiles from before it was recorded. */
    val screenShortSidePx: Int? = null,
    val screenLongSidePx: Int? = null,
    /** PowerManager.isSustainedPerformanceModeSupported. */
    val sustainedPerformanceSupported: Boolean = false,
    /** The app build and GPU driver setup the scan ran under; a different one means scanning again. */
    val driverKey: String = "",
) {
    /** Stable key for local history tables: changes when the phone or its OS build changes. */
    val deviceKey: String get() = "$manufacturer|$model|$buildFingerprint"

    companion object {
        const val SCHEMA_VERSION = 3
    }
}

interface DeviceProfiler {
    suspend fun profile(): DeviceProfile

    /** The last saved profile, rescanned when missing or when the OS build changed. */
    suspend fun current(): DeviceProfile
}
