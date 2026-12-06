package com.phonelauncher.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VulkanProbeGuardTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun marker() = File(tmp.root, "no_backup/${VulkanProbeGuard.FILE_NAME}")

    @Test
    fun runsTheProbeAndClearsTheMarker() {
        val guard = VulkanProbeGuard(marker())
        var markerDuringProbe = false
        assertEquals("ok", guard.run("fp1") { markerDuringProbe = marker().readText() == "fp1"; "ok" })
        assertTrue(markerDuringProbe)
        assertFalse(marker().exists())
    }

    @Test
    fun skipsAfterAnUnfinishedProbeOnTheSameBuild() {
        marker().apply { parentFile!!.mkdirs() }.writeText("fp1")
        var called = false
        assertNull(VulkanProbeGuard(marker()).run("fp1") { called = true; "ok" })
        assertFalse(called)
        assertTrue(marker().exists())
    }

    @Test
    fun retriesAfterAnOsUpdate() {
        marker().apply { parentFile!!.mkdirs() }.writeText("old")
        assertEquals("ok", VulkanProbeGuard(marker()).run("new") { "ok" })
        assertFalse(marker().exists())
    }

    @Test
    fun clearsTheMarkerWhenTheProbeThrows() {
        val guard = VulkanProbeGuard(marker())
        runCatching { guard.run("fp1") { error("boom") } }
        assertFalse(marker().exists())
        assertEquals("ok", guard.run("fp1") { "ok" })
    }
}
