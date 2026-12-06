package com.phonelauncher.app.fake

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfiler
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeDeviceProfiler @Inject constructor(private val timing: FakeTiming) : DeviceProfiler {
    override suspend fun profile(): DeviceProfile {
        timing.pause(1_800)
        return FakeData.device.copy(scannedAtEpochMs = System.currentTimeMillis())
    }

    override suspend fun current(): DeviceProfile = FakeData.device
}
