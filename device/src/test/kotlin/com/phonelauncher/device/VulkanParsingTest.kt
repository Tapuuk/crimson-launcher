package com.phonelauncher.device

import com.phonelauncher.core.model.VulkanInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VulkanParsingTest {
    private fun makeApi(major: Int, minor: Int, patch: Int, variant: Int = 0) =
        (variant shl 29) or (major shl 22) or (minor shl 12) or patch

    @Test
    fun decodesApiVersions() {
        assertEquals(VulkanVersion(1, 3, 128), VulkanParsing.apiVersion(makeApi(1, 3, 128)))
        assertEquals(VulkanVersion(1, 1, 0), VulkanParsing.apiVersion(4198400))
        assertEquals(VulkanVersion(1, 0, 61), VulkanParsing.apiVersion(4194365))
        assertEquals(VulkanVersion(1, 4, 303), VulkanParsing.apiVersion(makeApi(1, 4, 303, variant = 0)))
    }

    @Test
    fun formatsDriverVersions() {
        // Adreno sets the top bit, so the major comes out as 512.
        val adreno = (0x80000000L or (744L shl 12) or 6L).toInt()
        assertEquals("512.744.6", VulkanParsing.driverVersion(adreno, 0x5143))
        assertEquals("38.1.0", VulkanParsing.driverVersion(makeApi(38, 1, 0), 0x13B5))
        val nvidia = (535 shl 22) or (54 shl 14) or (3 shl 6)
        assertEquals("535.54.3.0", VulkanParsing.driverVersion(nvidia, 0x10DE))
    }

    @Test
    fun readsNativeProbeResult() {
        val fields = arrayOf(
            makeApi(1, 3, 128).toUInt().toString(),
            (0x80000000L or (744L shl 12) or 6L).toString(),
            "20803",
            "1",
            "Adreno (TM) 740",
            "VK_KHR_swapchain",
            "VK_KHR_dynamic_rendering",
            "VK_KHR_swapchain",
        )
        val info = VulkanParsing.fromProbe(fields)!!
        assertEquals(1, info.apiMajor)
        assertEquals(3, info.apiMinor)
        assertEquals(128, info.apiPatch)
        assertEquals("512.744.6", info.driverVersion)
        assertEquals("Adreno (TM) 740", info.deviceName)
        assertEquals(listOf("VK_KHR_swapchain", "VK_KHR_dynamic_rendering"), info.extensions)
        assertTrue(info.has(VulkanInfo.EXT_DYNAMIC_RENDERING))
        assertTrue(info.atLeast(1, 2))
    }

    @Test
    fun keepsSoftwareDevicesMarkedAsCpu() {
        val info = VulkanParsing.fromProbe(arrayOf(makeApi(1, 3, 0).toString(), "0", "4318", "4", "SwiftShader Device"))!!
        assertTrue(info.isCpu)
        assertEquals("SwiftShader Device", info.deviceName)
    }

    @Test
    fun rejectsMissingOrBrokenResults() {
        assertNull(VulkanParsing.fromProbe(null))
        assertNull(VulkanParsing.fromProbe(arrayOf("1", "2")))
        assertNull(VulkanParsing.fromProbe(arrayOf("x", "0", "0", "1", "GPU")))
        assertNull(VulkanParsing.fromProbe(arrayOf("0", "0", "0", "1", "GPU")))
    }

    @Test
    fun featureVersionGivesVersionOnly() {
        val info = VulkanParsing.fromFeatureVersion(makeApi(1, 1, 0))!!
        assertEquals(1 to 1, info.apiMajor to info.apiMinor)
        assertTrue(info.extensions.isEmpty())
        assertFalse(info.detailed)
        assertNull(info.features)
        assertNull(VulkanParsing.fromFeatureVersion(0))
    }

    @Test
    fun readsFeaturesApartFromExtensions() {
        val info = VulkanParsing.fromProbe(
            arrayOf(
                makeApi(1, 3, 0).toString(), "0", "20803", "1", "Adreno (TM) 830",
                "VK_KHR_swapchain", "features:queried", "feature:timelineSemaphore", "feature:multiDrawIndirect",
            ),
        )!!
        assertEquals(listOf("VK_KHR_swapchain"), info.extensions)
        assertEquals(listOf("timelineSemaphore", "multiDrawIndirect"), info.features)
        assertTrue(info.hasFeature("timelineSemaphore"))
        assertFalse(info.hasFeature("hostQueryReset"))
        assertTrue(info.detailed)
    }

    @Test
    fun featuresStayUnknownWhenTheProbeDidNotReadThem() {
        val info = VulkanParsing.fromProbe(arrayOf(makeApi(1, 1, 0).toString(), "0", "20803", "1", "Mali-G57", "VK_KHR_swapchain"))!!
        assertNull(info.features)
    }
}
