package com.phonelauncher.autosetup

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.MinecraftVersion
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.math.max

@Singleton
class HeapPolicyImpl @Inject constructor() : HeapPolicy {

    override fun defaultHeapMb(device: DeviceProfile): Int {
        val heap = ruleHeapMb(device.totalMemBytes)
        return if (device.is64Bit) heap else minOf(heap, HeapPolicy.CAP_32BIT_MB)
    }

    /**
     * Leaves Android, the GPU driver and the JVM's own off-heap memory at least 1.75 GB or a quarter
     * of RAM, whichever is larger (on a 4 GB device a 2.4 GB heap ran out of memory and the system killed the game, a 2.1 GB heap survived;
     * the game's own off-heap use was about 0.9 GB); at most 696 MB on 32-bit; never below the default.
     */
    override fun maxHeapMb(device: DeviceProfile): Int {
        val totalMb = totalMb(device.totalMemBytes)
        val reserveMb = max(RESERVE_MIN_MB.toDouble(), totalMb * RESERVE_FRACTION)
        val maxMb = floorToStep(totalMb - reserveMb)
        val capped = if (device.is64Bit) maxMb else minOf(maxMb, HeapPolicy.CAP_32BIT_MB)
        return max(capped, defaultHeapMb(device))
    }

    override fun minHeapMb(): Int = MIN_HEAP_MB

    /** [defaultHeapMb], or what [neededMb] asks when that is more, up to [maxHeapMb]. */
    override fun startHeapMb(device: DeviceProfile, minecraftVersion: String, loader: Loader, modCount: Int): Int {
        val default = defaultHeapMb(device)
        if (modCount <= 0) return default
        val needed = floorToStep(neededMb(minecraftVersion, loader, modCount).toDouble())
        return maxOf(default, minOf(needed, maxHeapMb(device)))
    }

    override fun memoryShortfall(device: DeviceProfile, minecraftVersion: String, loader: Loader, modCount: Int): MemoryShortfall? {
        if (modCount <= 0) return null
        val needed = neededMb(minecraftVersion, loader, modCount)
        val available = maxHeapMb(device)
        return if (needed > available) MemoryShortfall(needed, available) else null
    }

    /**
     * The game's own base plus a share per mod. A 1.12 Forge pack holds every baked model on the heap: SevTech's
     * 258 mods kept 2.7 GB live after loading and thrashed with 48 full collections at 2.9 GB. Fabric mods are lighter than Forge ones.
     */
    fun neededMb(minecraftVersion: String, loader: Loader, modCount: Int): Int {
        val parts = MinecraftVersion.parseOrNull(minecraftVersion)?.parts.orEmpty()
        val legacy = parts.getOrNull(0) == 1 && (parts.getOrNull(1) ?: Int.MAX_VALUE) <= LEGACY_LAST_MINOR
        val perMod = when {
            loader == Loader.FABRIC || loader == Loader.QUILT -> PER_MOD_LIGHT_MB
            legacy -> PER_MOD_LEGACY_MB
            else -> PER_MOD_MB
        }
        return BASE_MB + modCount * perMod
    }

    override fun isTooLowForMods(heapMb: Int): Boolean = heapMb < HeapPolicy.MODDED_MIN_MB

    /** True when the 32-bit cap, not the 36% rule, decides the default. */
    fun isCappedBy32Bit(device: DeviceProfile): Boolean =
        !device.is64Bit && ruleHeapMb(device.totalMemBytes) > HeapPolicy.CAP_32BIT_MB

    /** floor(totalMem × 0.36 / 64) × 64, in MB. */
    fun ruleHeapMb(totalMemBytes: Long): Int = floorToStep(totalMb(totalMemBytes) * HeapPolicy.FRACTION)

    private fun totalMb(bytes: Long): Double = bytes.coerceAtLeast(0) / BYTES_PER_MB

    private fun floorToStep(mb: Double): Int =
        (floor(mb / HeapPolicy.STEP_MB) * HeapPolicy.STEP_MB).toInt().coerceAtLeast(0)

    companion object {
        const val MIN_HEAP_MB = 512
        const val RESERVE_MIN_MB = 1792
        const val BASE_MB = 768
        const val PER_MOD_LEGACY_MB = 11
        const val PER_MOD_MB = 7
        const val PER_MOD_LIGHT_MB = 4
        private const val LEGACY_LAST_MINOR = 12
        const val RESERVE_FRACTION = 0.25
        private const val BYTES_PER_MB = 1024.0 * 1024.0
    }
}
