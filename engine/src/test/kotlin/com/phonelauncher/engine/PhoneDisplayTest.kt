package com.phonelauncher.engine

import com.phonelauncher.engine.game.PhoneDisplay
import com.phonelauncher.engine.game.PhoneDisplay.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDisplayTest {
    private val modes = listOf(Mode(1, 1080, 2400, 60f), Mode(2, 1080, 2400, 120f), Mode(3, 1080, 2400, 90f), Mode(4, 720, 1600, 144f))

    private fun pick(current: Mode, maxFps: Int?, all: List<Mode> = modes) = PhoneDisplay.refreshMode(all, current, maxFps)?.id

    @Test
    fun withoutALimitPicksTheFastestModeAtTheSameResolution() {
        assertEquals(2, pick(modes[0], null))
        assertNull("already the fastest", pick(modes[1], null))
        assertNull("only one mode", pick(modes[0], null, listOf(modes[0])))
    }

    @Test
    fun aLimitPicksTheLowestRateThatShowsEveryFrameEvenly() {
        assertEquals("60 FPS on 60 Hz, down from 120", 1, pick(modes[1], 60))
        assertEquals("30 FPS fits 60 Hz", 1, pick(modes[1], 30))
        assertEquals("45 FPS fits 90 Hz, not 60", 3, pick(modes[0], 45))
        assertNull("already on 60 Hz", pick(modes[0], 60))
        assertEquals("no even fit takes the fastest", 2, pick(modes[0], 100))
        assertEquals("a limit above every rate takes the fastest", 2, pick(modes[0], 260))
        assertEquals("59.94 Hz counts as 60", 5, pick(Mode(6, 1080, 2400, 120f), 60, listOf(Mode(5, 1080, 2400, 59.94f), Mode(6, 1080, 2400, 120f))))
    }

    @Test
    fun sustainedModeOnlyWhenAskedAndSupported() {
        val calls = mutableListOf<Boolean>()
        assertTrue(PhoneDisplay.requestSustained(requested = true, supported = true, set = { calls += it }))
        assertFalse(PhoneDisplay.requestSustained(requested = true, supported = false, set = { calls += it }))
        assertFalse(PhoneDisplay.requestSustained(requested = false, supported = true, set = { calls += it }))
        assertEquals(listOf(true), calls)
    }
}
