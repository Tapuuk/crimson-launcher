package com.phonelauncher.app.fake

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.HeapPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

@Singleton
class FakeHeapPolicy @Inject constructor() : HeapPolicy {
    override fun defaultHeapMb(device: DeviceProfile): Int {
        val totalMb = device.totalMemBytes / (1024.0 * 1024.0)
        val mb = (floor(totalMb * HeapPolicy.FRACTION / HeapPolicy.STEP_MB) * HeapPolicy.STEP_MB).toInt()
        return if (device.is64Bit) mb else minOf(mb, HeapPolicy.CAP_32BIT_MB)
    }

    override fun maxHeapMb(device: DeviceProfile): Int {
        val totalMb = device.totalMemBytes / (1024 * 1024)
        val mb = (totalMb * 0.6 / HeapPolicy.STEP_MB).toInt() * HeapPolicy.STEP_MB
        return if (device.is64Bit) mb else minOf(mb, HeapPolicy.CAP_32BIT_MB)
    }

    override fun minHeapMb(): Int = 512

    override fun isTooLowForMods(heapMb: Int): Boolean = heapMb < HeapPolicy.MODDED_MIN_MB
}
