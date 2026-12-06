package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionsFixturesTest {
    private val versions = listOf("1.7.10", "1.12.2", "1.13.2", "1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.1", "1.21.1", "1.21.11", "26.1", "26.3")

    private fun options(version: String): Map<String, String> =
        checkNotNull(javaClass.getResourceAsStream("/options/$version.txt")) { "no fixture for $version" }
            .bufferedReader().readLines()
            .mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
            .toMap()

    private fun has(key: String) = versions.filter { key in options(it) }

    @Test
    fun everyVersionHasAFixtureTheLauncherLeftItsKeysIn() {
        for (v in versions) {
            val o = options(v)
            assertEquals(v, "false", o["fullscreen"])
            assertTrue(v, o["overrideWidth"]!!.toInt() > 0)
            assertTrue(v, o["overrideHeight"]!!.toInt() > 0)
        }
    }

    @Test
    fun graphicsQualityMovedFromFancyGraphicsToGraphicsModeToGraphicsPreset() {
        assertEquals(listOf("1.7.10", "1.12.2", "1.13.2"), has("fancyGraphics"))
        assertEquals(listOf("1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.1", "1.21.1"), has("graphicsMode"))
        assertEquals(listOf("1.21.11", "26.1", "26.3"), has("graphicsPreset"))
        assertTrue(versions.none { "fabulousGraphics" in options(it) })
    }

    @Test
    fun cloudsAreRenamedThenQuoted() {
        assertEquals(listOf("1.7.10"), has("clouds"))
        assertEquals("true", options("1.18.2")["renderClouds"])
        assertEquals("\"true\"", options("1.19.4")["renderClouds"])
        assertEquals("\"true\"", options("26.3")["renderClouds"])
    }

    @Test
    fun ambientOcclusionIsANumberThenABoolean() {
        assertEquals("2", options("1.18.2")["ao"])
        assertEquals("true", options("1.19.4")["ao"])
    }

    @Test
    fun simulationDistanceAndChunkPriorityStartIn118() {
        assertEquals(listOf("1.18.2", "1.19.4", "1.20.1", "1.21.1", "1.21.11", "26.1", "26.3"), has("simulationDistance"))
        assertEquals(has("simulationDistance"), has("prioritizeChunkUpdates"))
    }

    @Test
    fun theDefaultFovOf70IsStoredAsZeroOnEveryVersion() {
        for (v in versions) assertEquals(v, "0.0", options(v)["fov"])
    }

    @Test
    fun theGraphicsApiKeyIsOnlyInThe26Fixture() {
        assertEquals(listOf("26.3"), has("preferredGraphicsBackend"))
        assertEquals("\"default\"", options("26.3")["preferredGraphicsBackend"])
        assertFalse("26.1 predates the setting", "preferredGraphicsBackend" in options("26.1"))
    }
}
