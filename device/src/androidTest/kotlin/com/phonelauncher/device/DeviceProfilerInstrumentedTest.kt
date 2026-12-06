package com.phonelauncher.device

import android.content.pm.PackageManager
import android.opengl.EGL14
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class DeviceProfilerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val marker = File(context.noBackupFilesDir, VulkanProbeGuard.FILE_NAME)

    private val vulkanFeature: Int
        get() = context.packageManager.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version ?: 0

    private class MemoryStore : DeviceProfileStore {
        var saved: DeviceProfile? = null
        override suspend fun load(): DeviceProfile? = saved
        override suspend fun save(profile: DeviceProfile) {
            saved = profile
        }
    }

    @Before
    fun clearMarker() {
        marker.delete()
    }

    @Test
    fun profilesThisDevice() = runTest(timeout = 60.seconds) {
        val store = MemoryStore()
        val profiler = DeviceProfilerImpl(store, AndroidDeviceScanner(context, Dispatchers.IO))
        val profile = profiler.profile()
        Log.i(TAG, "profile " + Json.encodeToString(DeviceProfile.serializer(), profile))
        val slim = profile.copy(
            gpu = profile.gpu?.copy(glExtensions = listOf("${profile.gpu?.glExtensions?.size} extensions")),
            vulkan = profile.vulkan?.copy(extensions = listOf("${profile.vulkan?.extensions?.size} extensions")),
        )
        Log.i(TAG, "summary " + Json.encodeToString(DeviceProfile.serializer(), slim))

        assertEquals(Build.VERSION.SDK_INT, profile.androidSdk)
        assertEquals(Build.FINGERPRINT, profile.buildFingerprint)
        assertEquals(Process.is64Bit(), profile.is64Bit)
        assertEquals(Build.SUPPORTED_ABIS.mapNotNull(Abi::fromAndroidName), profile.abis)
        assertTrue(profile.abis.isNotEmpty())
        assertTrue("totalMem ${profile.totalMemBytes}", profile.totalMemBytes > 512L * 1024 * 1024)
        assertTrue(profile.cpuCores >= 1)
        assertEquals(profile.cpuCores, profile.cpuMaxFreqKhz.size)

        assertNotNull("GLES probe returned nothing", profile.gpu)
        val gpu = profile.gpu!!
        assertTrue(gpu.renderer.isNotBlank())
        assertTrue(gpu.vendorString.isNotBlank())
        assertTrue(gpu.glVersionString.startsWith("OpenGL ES"))
        assertTrue(gpu.glesMajor >= 2)
        assertTrue(gpu.glExtensions.isNotEmpty())

        if (vulkanFeature != 0) {
            val vulkan = profile.vulkan
            assertNotNull("Phone reports Vulkan but the profile has none", vulkan)
            assertTrue(vulkan!!.apiMajor >= 1)
            assertNotEquals("Native probe did not run; got the feature-flag fallback", "unknown", vulkan.deviceName)
            assertTrue(vulkan.deviceName.isNotBlank())
            assertTrue(vulkan.extensions.isNotEmpty())
            assertTrue(vulkan.detailed)
            Log.i(TAG, "vulkan features " + vulkan.features)
            if (vulkan.atLeast(1, 2)) assertNotNull("Vulkan 1.2 device but the probe read no features", vulkan.features)
        } else {
            assertEquals(null, profile.vulkan)
        }
        assertFalse("Probe marker left behind", marker.exists())

        assertSame(store.saved, profile)
        assertSame(profile, profiler.current())
    }

    @Test
    fun nativeVulkanProbeGivesTheSameResultEveryTime() {
        val results = List(3) { VulkanParsing.fromProbe(VulkanNative.probeOrNull()) }
        assertEquals(results[0], results[1])
        assertEquals(results[0], results[2])
        if (vulkanFeature != 0) assertNotNull(results[0])
    }

    @Test
    fun unfinishedProbeFallsBackToTheFeatureFlag() = runTest(timeout = 60.seconds) {
        marker.parentFile!!.mkdirs()
        marker.writeText(Build.FINGERPRINT)
        val profile = AndroidDeviceScanner(context, Dispatchers.IO).scan()
        if (vulkanFeature != 0) {
            assertEquals("unknown", profile.vulkan!!.deviceName)
            assertTrue(profile.vulkan!!.extensions.isEmpty())
            assertFalse(profile.vulkan!!.detailed)
        } else {
            assertEquals(null, profile.vulkan)
        }
        assertTrue(marker.exists())
    }

    @Test
    fun glesProbeDestroysItsContextAndSurface() = runTest(timeout = 30.seconds) {
        repeat(3) {
            var teardown: GlesTeardown? = null
            assertNotNull(GlesProbe.read { teardown = it })
            assertEquals(GlesTeardown(released = true, surfaceDestroyed = true, contextDestroyed = true), teardown)
        }
        assertEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
    }

    companion object {
        const val TAG = "DeviceProfileTest"
    }
}
