package com.phonelauncher.device

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.DeviceProfiler
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceProfilerImpl @Inject constructor(
    private val store: DeviceProfileStore,
    private val scanner: DeviceScanner,
) : DeviceProfiler {
    private val lock = Mutex()
    @Volatile private var cached: DeviceProfile? = null

    override suspend fun profile(): DeviceProfile = lock.withLock {
        scanAndSave().also { cached = it }
    }

    override suspend fun current(): DeviceProfile {
        val fingerprint = scanner.buildFingerprint()
        cached?.takeIf { it.schemaVersion == DeviceProfile.SCHEMA_VERSION && it.buildFingerprint == fingerprint }?.let { return it }
        return lock.withLock {
            cached?.takeIf { it.schemaVersion == DeviceProfile.SCHEMA_VERSION && it.buildFingerprint == fingerprint }?.let { return@withLock it }
            val saved = runCatching { store.load() }.getOrNull()
            val resolved = if (saved != null &&
                saved.schemaVersion == DeviceProfile.SCHEMA_VERSION &&
                saved.buildFingerprint == fingerprint &&
                saved.driverKey == scanner.driverKey()
            ) {
                saved
            } else {
                scanAndSave()
            }
            cached = resolved
            resolved
        }
    }

    private suspend fun scanAndSave(): DeviceProfile {
        val profile = scanner.scan().copy(driverKey = scanner.driverKey())
        store.save(profile)
        return profile
    }
}
