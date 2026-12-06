package com.phonelauncher.device

import java.io.File

/**
 * Remembers a native Vulkan probe that never finished. A driver crash kills the process inside
 * the probe, so the marker written before the call survives and later scans on the same OS build
 * skip the probe instead of crashing again.
 */
class VulkanProbeGuard(private val marker: File) {

    fun <T> run(buildFingerprint: String, probe: () -> T?): T? {
        if (unfinishedOn(buildFingerprint)) return null
        try {
            marker.parentFile?.mkdirs()
            marker.writeText(buildFingerprint)
        } catch (_: Exception) {
            return null
        }
        try {
            return probe()
        } finally {
            marker.delete()
        }
    }

    fun unfinishedOn(buildFingerprint: String): Boolean =
        try {
            marker.exists() && marker.readText() == buildFingerprint
        } catch (_: Exception) {
            true
        }

    companion object {
        const val FILE_NAME = "vulkan-probe.started"
    }
}
