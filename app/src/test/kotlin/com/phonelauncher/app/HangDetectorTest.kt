package com.phonelauncher.app

import com.phonelauncher.app.launch.HangDetector
import com.phonelauncher.app.launch.HangKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HangDetectorTest {
    private val min = 60_000L
    private val poll = 5_000L

    private fun detector() = HangDetector(loadingQuietMs = 5 * min, frozenMs = 90_000, loadingWindowMs = 10 * min)

    private fun HangDetector.run(
        ms: Long,
        logGrew: Boolean = false,
        flowing: Boolean = true,
        seen: Boolean = true,
        title: Boolean = false,
        visible: Boolean = true,
    ): HangKind? {
        var t = 0L
        while (t < ms) {
            tick(HangDetector.Tick(poll, logGrew, flowing, seen, title, visible))?.let { return it }
            t += poll
        }
        return null
    }

    @Test
    fun aQuietLogWhileLoadingIsAHangEvenWhenTheLoadingScreenStillDraws() {
        assertNull(detector().run(5 * min - poll))
        assertEquals(HangKind.QUIET_WHILE_LOADING, detector().run(5 * min))
    }

    @Test
    fun aLogThatKeepsGrowingWhileLoadingNeverTrips() {
        assertNull(detector().run(9 * min, logGrew = true))
    }

    @Test
    fun aSingleLineResetsTheQuietTime() {
        val d = detector()
        assertNull(d.run(4 * min))
        d.tick(HangDetector.Tick(poll, true, true, true, false, true))
        assertNull(d.run(4 * min))
        assertEquals(HangKind.QUIET_WHILE_LOADING, d.run(2 * min))
    }

    @Test
    fun aQuietLogAtTheTitleScreenIsNotAHang() {
        assertNull(detector().run(30 * min, title = true))
    }

    @Test
    fun frozenFramesInGameAreAHangAfterNinetySeconds() {
        assertNull(detector().run(85_000, flowing = false, title = true))
        assertEquals(HangKind.FROZEN, detector().run(90_000, flowing = false, title = true))
    }

    @Test
    fun framesThatComeBackResetTheFrozenTime() {
        val d = detector()
        assertNull(d.run(80_000, flowing = false, title = true))
        assertNull(d.run(poll, flowing = true, title = true))
        assertNull(d.run(80_000, flowing = false, title = true))
    }

    @Test
    fun frozenFramesBeforeAnyFrameWasDrawnAreNotCounted() {
        assertNull(detector().run(30 * min, flowing = false, seen = false, title = true))
    }

    @Test
    fun timeOffScreenCountsForNeitherRule() {
        val d = detector()
        assertNull(d.run(20 * min, visible = false))
        assertNull(d.run(4 * min))
        assertEquals(HangKind.QUIET_WHILE_LOADING, d.run(2 * min))
    }

    @Test
    fun keepWaitingTurnsTheLoadingRuleOffAndRestartsTheFrozenTime() {
        val d = detector()
        assertEquals(HangKind.QUIET_WHILE_LOADING, d.run(6 * min))
        d.keepWaiting()
        assertNull(d.run(3 * min))
    }

    @Test
    fun aQuietLogThatStartedAfterTheLoadingWindowIsNotALoadingHang() {
        val d = detector()
        assertNull(d.run(9 * min, logGrew = true))
        assertNull(d.run(3 * min, logGrew = false))
    }

    @Test
    fun withoutATitleLineTheFrozenRuleTakesOverAfterTheLoadingWindow() {
        val d = detector()
        assertNull(d.run(11 * min, logGrew = true))
        assertEquals(HangKind.FROZEN, d.run(2 * min, flowing = false))
    }
}
