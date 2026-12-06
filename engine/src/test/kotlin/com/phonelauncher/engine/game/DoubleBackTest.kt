package com.phonelauncher.engine.game

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleBackTest {
    @Test fun aSingleBackIsNotADoubleBack() {
        assertFalse(DoubleBack().onBack(1_000))
    }

    @Test fun twoBacksWithinTheWindowAreADoubleBack() {
        val d = DoubleBack()
        assertFalse(d.onBack(1_000))
        assertTrue(d.onBack(1_300))
    }

    @Test fun theWindowEndsAtFourHundredMilliseconds() {
        val d = DoubleBack()
        d.onBack(1_000)
        assertTrue(d.onBack(1_400))
        d.onBack(5_000)
        assertFalse(d.onBack(5_401))
    }

    @Test fun aThirdBackStartsANewPair() {
        val d = DoubleBack()
        d.onBack(1_000)
        assertTrue(d.onBack(1_100))
        assertFalse(d.onBack(1_200))
        assertTrue(d.onBack(1_300))
    }

    @Test fun aSlowSecondBackStartsANewPair() {
        val d = DoubleBack()
        d.onBack(1_000)
        assertFalse(d.onBack(2_000))
        assertTrue(d.onBack(2_200))
    }
}
