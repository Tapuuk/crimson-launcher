package com.phonelauncher.device

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DeviceProfilerImplTest {
    private class FakeStore(var saved: DeviceProfile? = null) : DeviceProfileStore {
        var saves = 0
        override suspend fun load(): DeviceProfile? = saved
        override suspend fun save(profile: DeviceProfile) {
            saves++
            saved = profile
        }
    }

    private class FakeScanner(var fingerprint: String, var driver: String = "") : DeviceScanner {
        var scans = 0
        override fun buildFingerprint(): String = fingerprint
        override suspend fun driverKey(): String = driver
        override suspend fun scan(): DeviceProfile {
            scans++
            return profile(fingerprint, scannedAt = scans.toLong())
        }
    }

    companion object {
        fun profile(fingerprint: String, scannedAt: Long = 0) = DeviceProfile(
            manufacturer = "Google",
            model = "Pixel",
            socModel = null,
            hardware = "hw",
            androidSdk = 35,
            androidRelease = "15",
            buildFingerprint = fingerprint,
            abis = listOf(Abi.ARM64_V8A),
            is64Bit = true,
            cpuCores = 8,
            cpuMaxFreqKhz = List(8) { null },
            totalMemBytes = 8L shl 30,
            gpu = null,
            vulkan = null,
            thermalHeadroomAvailable = false,
            scannedAtEpochMs = scannedAt,
        )
    }

    @Test
    fun scansAndSavesWhenNothingIsSaved() = runTest {
        val store = FakeStore()
        val scanner = FakeScanner("fp1")
        val result = DeviceProfilerImpl(store, scanner).current()
        assertEquals(1, scanner.scans)
        assertEquals(1, store.saves)
        assertSame(result, store.saved)
    }

    @Test
    fun reusesSavedProfileWhenFingerprintMatches() = runTest {
        val saved = profile("fp1", scannedAt = 42)
        val store = FakeStore(saved)
        val scanner = FakeScanner("fp1")
        assertSame(saved, DeviceProfilerImpl(store, scanner).current())
        assertEquals(0, scanner.scans)
        assertEquals(0, store.saves)
    }

    @Test
    fun rescansAfterADriverChangeWithoutAnOsUpdate() = runTest {
        val store = FakeStore(profile("fp1").copy(driverKey = "app1|Adreno/V@0762.10"))
        val scanner = FakeScanner("fp1", driver = "app1|Adreno/V@0800.5")
        val result = DeviceProfilerImpl(store, scanner).current()
        assertEquals(1, scanner.scans)
        assertEquals("app1|Adreno/V@0800.5", result.driverKey)
        assertEquals("app1|Adreno/V@0800.5", store.saved?.driverKey)
        assertSame(result, DeviceProfilerImpl(store, scanner).current())
        assertEquals(1, scanner.scans)
    }

    @Test
    fun rescansAfterOsUpdate() = runTest {
        val store = FakeStore(profile("old"))
        val scanner = FakeScanner("new")
        val result = DeviceProfilerImpl(store, scanner).current()
        assertEquals("new", result.buildFingerprint)
        assertEquals(1, scanner.scans)
        assertEquals("new", store.saved?.buildFingerprint)
    }

    @Test
    fun rescansWhenSavedSchemaIsOld() = runTest {
        val store = FakeStore(profile("fp1").copy(schemaVersion = 0))
        val scanner = FakeScanner("fp1")
        DeviceProfilerImpl(store, scanner).current()
        assertEquals(1, scanner.scans)
    }

    @Test
    fun profileAlwaysRescans() = runTest {
        val store = FakeStore(profile("fp1"))
        val scanner = FakeScanner("fp1")
        val profiler = DeviceProfilerImpl(store, scanner)
        profiler.profile()
        profiler.profile()
        assertEquals(2, scanner.scans)
        assertEquals(2, store.saves)
    }
}
