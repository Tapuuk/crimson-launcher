package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaxFpsTest {
    @Test
    fun maxFpsFrom17On() {
        listOf("1.7.2", "1.7.10", "1.8.9", "1.16.5", "1.21.4", "26.1", "1.7.10-pre4", "13w36a", "13w41b", "14w02a", "24w14a").forEach {
            assertEquals(it, MaxFps.KEY, MaxFps.key(it))
        }
    }

    @Test
    fun fpsLimitFromAlphaTo16() {
        listOf("1.6.4", "1.5.2", "1.0", "13w26a", "12w50a", "b1.7.3", "a1.2.6").forEach {
            assertEquals(it, MaxFps.LEGACY_KEY, MaxFps.key(it))
        }
        listOf("c0.30_01c", "rd-132211", "inf-20100618", "in-20100223").forEach { assertNull(it, MaxFps.key(it)) }
    }

    @Test
    fun anyLimitIsPowerSaverBefore17() {
        assertEquals("maxFps" to "45", MaxFps.option(45, "1.12.2"))
        assertEquals("fpsLimit" to "2", MaxFps.option(60, "1.6.4"))
        assertNull(MaxFps.option(30, "rd-132211"))
    }
}
