package com.phonelauncher.device

internal object VulkanNative {
    private val loaded: Boolean = try {
        System.loadLibrary("deviceprobe")
        true
    } catch (_: Throwable) {
        false
    }

    // TODO(device-test): untested on Mali drivers, and VulkanProbeGuard skipping a driver that crashed is untested on a phone.
    fun probeOrNull(): Array<String>? = if (loaded) {
        try {
            probe()
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }

    @JvmStatic
    private external fun probe(): Array<String>?
}
