package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinecraftVersionTest {
    private fun v(s: String) = MinecraftVersion.parseOrNull(s)!!

    @Test fun ordersReleases() {
        assertTrue(v("1.7.10") < v("1.12.2"))
        assertTrue(v("1.16.5") < v("1.17"))
        assertTrue(v("1.21.11") < v("26.1"))
        assertTrue(v("1.20").compareTo(v("1.20.0")) == 0)
        assertTrue(v("1.21-pre1") < v("1.21"))
    }

    @Test fun ordersQualifiersByKindThenNumber() {
        assertTrue(v("1.21.5-pre2") < v("1.21.5-pre10"))
        assertTrue(v("1.21.5-rc1") > v("1.21.5-pre10"))
        val inOrder = listOf("26.1-snapshot-1", "26.1-snapshot-10", "26.1-pre-1", "26.1-pre-10", "26.1-rc-1", "26.1-rc-2", "26.1")
        inOrder.zipWithNext().forEach { (a, b) -> assertTrue("$a < $b", v(a) < v(b)) }
        assertEquals(inOrder, inOrder.reversed().sortedBy(::v))
        assertTrue(v("1.14 Pre-Release 2") < v("1.14 Pre-Release 10"))
        assertTrue(v("1.21-pre01").compareTo(v("1.21-pre1")) != 0)
    }

    @Test fun ranges() {
        assertTrue(VersionRange("1.17", "1.21.11").contains("1.20.1"))
        assertFalse(VersionRange("1.17", null).contains("1.16.5"))
        assertTrue(VersionRange().contains("anything"))
        assertFalse(VersionRange(min = "1.17").contains("24w14a"))
    }

    @Test fun admitsSnapshotsAndPreReleasesOfTheBound() {
        val from117 = VersionRange(min = "1.17")
        listOf("24w14a", "25w31a", "1.17-pre1", "1.17-rc1", "1.17 Pre-Release 1", "1.21.11-rc3", "26.1-pre2").forEach {
            assertTrue(it, from117.admits(it))
        }
        listOf("1.16.5", "1.16.5-pre1", "20w14a", "b1.7.3", "1.17-snapshot-1").forEach { assertFalse(it, from117.admits(it)) }
        val krypton = VersionRange(max = "1.16.5")
        assertTrue(krypton.admits("1.16.5-rc1"))
        assertFalse(krypton.admits("1.17-pre1"))
        val vulkan = VersionRange(min = "26.2")
        assertTrue(vulkan.admits("26.2-pre1"))
        assertFalse(vulkan.admits("26.2-snapshot-1"))
    }
}
