package com.phonelauncher.autosetup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AutoSetupRulesTest {
    private val rules = Fixtures.rules

    private fun era(version: String) = rules.eraFor(version).id

    @Test
    fun loadsTheShippedRules() {
        assertEquals(AutoSetupRules.SCHEMA_VERSION, rules.schemaVersion)
        assertEquals(listOf("native_vulkan", "mobileglues", "zink", "gl4es"), rules.renderers.map { it.id })
    }

    @Test
    fun mapsVersionsToEras() {
        assertEquals("legacy", era("1.7.10"))
        assertEquals("legacy", era("1.12.2"))
        assertEquals("legacy", era("1.16.5"))
        assertEquals("modern", era("1.17"))
        assertEquals("modern", era("1.17-pre1"))
        assertEquals("modern", era("1.20.1"))
        assertEquals("modern", era("1.21.4"))
        assertEquals("modern", era("26.1"))
        assertEquals("vulkan_backend", era("26.2"))
        assertEquals("vulkan_backend", era("26.2-snapshot-1"))
        assertEquals("vulkan_backend", era("26.4"))
        assertEquals("vulkan_backend", era("27.1"))
    }

    @Test
    fun mapsWeeklySnapshotsAndOddIds() {
        assertEquals("modern", era("20w45a"))
        assertEquals("modern", era("24w14a"))
        assertEquals("legacy", era("20w30a"))
        assertEquals("legacy", era("b1.7.3"))
        assertEquals("legacy", era("rd-132211"))
    }

    @Test
    fun aprilFoolsSnapshotsFollowTheReleaseTheyWereBuiltOn() {
        assertEquals("legacy", era("20w14infinite"))
        assertEquals("modern", era("22w13oneblockatatime"))
        assertEquals("modern", era("23w13a_or_b"))
        assertEquals("modern", era("24w14potato"))
        assertEquals("modern", era("25w14craftmine"))
    }

    @Test
    fun rejectsOtherSchemasAndUnknownRenderers() {
        assertThrows(IllegalArgumentException::class.java) {
            AutoSetupRules.parse("""{"schemaVersion":2,"eras":[{"id":"a","renderers":[]}],"renderers":[],"jvmFlags":[],"xmsMaxMb":512}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AutoSetupRules.parse("""{"schemaVersion":1,"eras":[{"id":"a","renderers":["nope"]}],"renderers":[],"jvmFlags":[],"xmsMaxMb":512}""")
        }
    }
}
