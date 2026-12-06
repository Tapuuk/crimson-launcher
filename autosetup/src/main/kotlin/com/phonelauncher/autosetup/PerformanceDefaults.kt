package com.phonelauncher.autosetup

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DisplayConfig
import com.phonelauncher.core.model.Reason
import kotlin.math.ceil

/**
 * Window defaults by phone class, after Amethyst's: a strong phone renders with a short side of about 1080 px and
 * holds sustained clocks where Android offers them, any other phone renders at about 720 px.
 */
object PerformanceDefaults {
    const val STRONG_SHORT_SIDE_PX = 1080
    const val WEAK_SHORT_SIDE_PX = 720
    private const val STRONG_MIN_SDK = 29
    private const val STRONG_MIN_MEM_BYTES = 4L * 1024 * 1024 * 1024
    private const val STRONG_MIN_CORES = 5
    private const val SCALE_STEP_PERCENT = 5

    /** More than 4 GB of RAM, a 1080 px short side, more than four cores, and big and little cores. */
    fun isStrong(device: DeviceProfile): Boolean {
        val freqs = device.cpuMaxFreqKhz.filterNotNull()
        val sameFreq = freqs.size == device.cpuCores && freqs.distinct().size == 1
        return device.androidSdk >= STRONG_MIN_SDK &&
            device.totalMemBytes > STRONG_MIN_MEM_BYTES &&
            (device.screenShortSidePx ?: 0) >= STRONG_SHORT_SIDE_PX &&
            device.cpuCores >= STRONG_MIN_CORES &&
            !sameFreq
    }

    /** Scale that brings the short side down to the class's target, rounded up to 5 %; 1 when it is already there. */
    fun resolutionScale(device: DeviceProfile, strong: Boolean = isStrong(device)): Float {
        val short = device.screenShortSidePx ?: return 1f
        val target = if (strong) STRONG_SHORT_SIDE_PX else WEAK_SHORT_SIDE_PX
        if (short <= target) return 1f
        val percent = ceil(100.0 * target / short / SCALE_STEP_PERCENT).toInt() * SCALE_STEP_PERCENT
        return percent / 100f
    }

    fun sustainedPerformance(device: DeviceProfile, strong: Boolean = isStrong(device)): Boolean =
        strong && device.sustainedPerformanceSupported

    fun choose(device: DeviceProfile): Pair<DisplayConfig, List<Reason>> {
        val strong = isStrong(device)
        val scale = resolutionScale(device, strong)
        val sustained = sustainedPerformance(device, strong)
        val reasons = buildList {
            if (scale < 1f) {
                val short = device.screenShortSidePx ?: 0
                add(Reasons.resolutionScale((scale * 100).toInt(), (short * scale).toInt()))
            }
            if (sustained) add(Reasons.sustainedPerformance())
        }
        return DisplayConfig(resolutionScale = scale, sustainedPerformance = sustained) to reasons
    }
}
