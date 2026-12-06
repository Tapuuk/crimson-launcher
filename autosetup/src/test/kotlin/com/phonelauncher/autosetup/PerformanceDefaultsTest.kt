package com.phonelauncher.autosetup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceDefaultsTest {
    private val gb = 1024L * 1024 * 1024
    private val bigLittle = listOf(2_000_000L, 2_000_000L, 2_000_000L, 2_000_000L, 2_800_000L, 2_800_000L, 2_800_000L, 3_200_000L)

    private fun phone(short: Int?, long: Int?, memGb: Long, freqs: List<Long?> = bigLittle, sdk: Int = 34, sustained: Boolean = true) =
        Fixtures.device("p", memGb * gb).copy(
            screenShortSidePx = short, screenLongSidePx = long, cpuMaxFreqKhz = freqs, androidSdk = sdk,
            sustainedPerformanceSupported = sustained,
        )

    @Test
    fun strongQhdPhoneRendersAt1080() {
        val d = phone(1440, 3120, 12)
        assertTrue(PerformanceDefaults.isStrong(d))
        assertEquals(0.75f, PerformanceDefaults.resolutionScale(d))
        val (display, reasons) = PerformanceDefaults.choose(d)
        assertEquals(0.75f, display.resolutionScale)
        assertTrue(display.sustainedPerformance)
        assertEquals(listOf("resolution_scale", "sustained_performance"), reasons.map { it.code })
        assertEquals("1080", reasons[0].args["pixels"])
    }

    @Test
    fun strongPhoneWithoutSustainedModeNeverAsksForIt() {
        val d = phone(1440, 3120, 12, sustained = false)
        assertTrue(PerformanceDefaults.isStrong(d))
        val (display, reasons) = PerformanceDefaults.choose(d)
        assertFalse(display.sustainedPerformance)
        assertEquals(listOf("resolution_scale"), reasons.map { it.code })
    }

    @Test
    fun weakHdPhoneStaysNative() {
        val d = phone(720, 1600, 4)
        assertFalse(PerformanceDefaults.isStrong(d))
        val (display, reasons) = PerformanceDefaults.choose(d)
        assertEquals(1f, display.resolutionScale)
        assertFalse(display.sustainedPerformance)
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun weakFullHdPhoneRendersAt720RoundedUpTo5Percent() {
        val d = phone(1080, 2400, 3)
        assertEquals(0.7f, PerformanceDefaults.resolutionScale(d))
    }

    @Test
    fun equalCoresOldAndroidAndMissingScreenAreNotStrong() {
        assertFalse(PerformanceDefaults.isStrong(phone(1440, 3120, 12, freqs = List(8) { 2_000_000L })))
        assertFalse(PerformanceDefaults.isStrong(phone(1440, 3120, 12, sdk = 28)))
        assertFalse(PerformanceDefaults.isStrong(phone(null, null, 12)))
        assertEquals(1f, PerformanceDefaults.resolutionScale(phone(null, null, 12)))
    }

    @Test
    fun unreadableFrequenciesDoNotCountAsEqualCores() {
        assertTrue(PerformanceDefaults.isStrong(phone(1080, 2400, 8, freqs = List(8) { null })))
    }
}
