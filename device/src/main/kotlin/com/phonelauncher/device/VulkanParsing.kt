package com.phonelauncher.device

import com.phonelauncher.core.model.VulkanInfo

data class VulkanVersion(val major: Int, val minor: Int, val patch: Int)

object VulkanParsing {
    private const val VENDOR_NVIDIA = 0x10DE
    private const val FEATURES_QUERIED = "features:queried"
    private const val FEATURE_PREFIX = "feature:"

    /** Decodes a packed VK_API_VERSION value; the top 3 variant bits are ignored. */
    fun apiVersion(packed: Int): VulkanVersion = VulkanVersion(
        major = (packed ushr 22) and 0x7F,
        minor = (packed ushr 12) and 0x3FF,
        patch = packed and 0xFFF,
    )

    /** Formats a driverVersion the way its vendor packs it. */
    fun driverVersion(packed: Int, vendorId: Int): String = when (vendorId) {
        VENDOR_NVIDIA -> listOf(
            (packed ushr 22) and 0x3FF,
            (packed ushr 14) and 0xFF,
            (packed ushr 6) and 0xFF,
            packed and 0x3F,
        ).joinToString(".")
        else -> listOf(packed ushr 22, (packed ushr 12) and 0x3FF, packed and 0xFFF).joinToString(".")
    }

    /**
     * Reads the array the native probe returns:
     * apiVersion, driverVersion, vendorId, deviceType (all unsigned decimal), deviceName, extensions...,
     * then, when the features were read, "features:queried" and "feature:<name>" for each one the device has.
     * Null when the probe found nothing usable.
     */
    fun fromProbe(fields: Array<String>?): VulkanInfo? {
        if (fields == null || fields.size < 5) return null
        val api = fields[0].toUIntOrNull()?.toInt() ?: return null
        val driver = fields[1].toUIntOrNull()?.toInt() ?: return null
        val vendorId = fields[2].toUIntOrNull()?.toInt() ?: return null
        val deviceType = fields[3].toUIntOrNull()?.toInt() ?: return null
        val version = apiVersion(api)
        if (version.major == 0) return null
        val rest = fields.drop(5).filter { it.isNotBlank() }.distinct()
        val features = rest.filter { it.startsWith(FEATURE_PREFIX) }.map { it.removePrefix(FEATURE_PREFIX) }
        return VulkanInfo(
            apiMajor = version.major,
            apiMinor = version.minor,
            apiPatch = version.patch,
            driverVersion = driverVersion(driver, vendorId),
            deviceName = fields[4],
            extensions = rest.filter { !it.startsWith(FEATURE_PREFIX) && it != FEATURES_QUERIED },
            deviceType = deviceType,
            features = if (FEATURES_QUERIED in rest) features else null,
        )
    }

    /** Version-only info from PackageManager's FEATURE_VULKAN_HARDWARE_VERSION, used when the native probe fails. */
    fun fromFeatureVersion(packed: Int): VulkanInfo? {
        if (packed == 0) return null
        val version = apiVersion(packed)
        return VulkanInfo(
            apiMajor = version.major,
            apiMinor = version.minor,
            apiPatch = version.patch,
            driverVersion = "unknown",
            deviceName = "unknown",
            extensions = emptyList(),
            detailed = false,
        )
    }
}
