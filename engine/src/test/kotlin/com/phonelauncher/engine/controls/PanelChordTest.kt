package com.phonelauncher.engine.controls

import android.view.KeyEvent
import com.phonelauncher.engine.controls.PanelChord.Out
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PanelChordTest {
    private val chord = PanelChord()
    private val select = KeyEvent.KEYCODE_BUTTON_SELECT
    private val start = KeyEvent.KEYCODE_BUTTON_START
    private val a = KeyEvent.KEYCODE_BUTTON_A

    @Test fun theGuideButtonTogglesOnPressOnly() {
        assertEquals(listOf(Out.Toggle), chord.key(KeyEvent.KEYCODE_BUTTON_MODE, true, 0))
        assertEquals(emptyList<Out>(), chord.key(KeyEvent.KEYCODE_BUTTON_MODE, false, 50))
        assertNull(chord.deadline)
    }

    @Test fun selectAndStartTogetherToggleAndNeitherReachesTheGame() {
        assertEquals(emptyList<Out>(), chord.key(select, true, 0))
        assertEquals(listOf(Out.Toggle), chord.key(start, true, 100))
        assertEquals(emptyList<Out>(), chord.key(start, false, 300))
        assertEquals(emptyList<Out>(), chord.key(select, false, 320))
        assertEquals(emptyList<Out>(), chord.tick(1000))
    }

    @Test fun aControllerWithAGuideButtonCanStillUseTheChord() {
        chord.key(KeyEvent.KEYCODE_BUTTON_MODE, true, 0)
        chord.key(KeyEvent.KEYCODE_BUTTON_MODE, false, 20)
        assertEquals(emptyList<Out>(), chord.key(start, true, 500))
        assertEquals(listOf(Out.Toggle), chord.key(select, true, 520))
    }

    @Test fun startAloneReachesTheGameOnceTheWindowPasses() {
        assertEquals(emptyList<Out>(), chord.key(start, true, 0))
        assertEquals(PanelChord.WINDOW_MS, chord.deadline)
        assertEquals(emptyList<Out>(), chord.tick(100))
        assertEquals(listOf(Out.Key(start, true)), chord.tick(150))
        assertEquals(listOf(Out.Key(start, false)), chord.key(start, false, 400))
    }

    @Test fun aQuickTapOfStartStillPressesAndReleasesIt() {
        chord.key(start, true, 0)
        assertEquals(emptyList<Out>(), chord.key(start, false, 40))
        assertEquals(listOf(Out.Key(start, true), Out.Key(start, false)), chord.tick(150))
    }

    @Test fun aDoubleTapOfStartInsideTheWindowIsTwoPresses() {
        chord.key(start, true, 0)
        chord.key(start, false, 30)
        assertEquals(listOf(Out.Key(start, true), Out.Key(start, false)), chord.key(start, true, 60))
        assertEquals(emptyList<Out>(), chord.key(start, false, 90))
        assertEquals(210L, chord.deadline)
        assertEquals(listOf(Out.Key(start, true), Out.Key(start, false)), chord.tick(210))
    }

    @Test fun aPartnerTooLateIsTwoSeparatePresses() {
        chord.key(select, true, 0)
        val out = chord.key(start, true, 200)
        assertEquals(listOf(Out.Key(select, true)), out)
        assertEquals(listOf(Out.Key(start, true)), chord.tick(350))
    }

    @Test fun anotherButtonLetsTheWaitingPressGoFirst() {
        chord.key(start, true, 0)
        assertEquals(listOf(Out.Key(start, true), Out.Key(a, true)), chord.key(a, true, 20))
        assertNull(chord.deadline)
        assertEquals(listOf(Out.Key(a, false)), chord.key(a, false, 40))
        assertEquals(listOf(Out.Key(start, false)), chord.key(start, false, 60))
    }

    @Test fun flushLetsTheWaitingPressGoForTheCaller() {
        chord.key(select, true, 0, device = 3)
        chord.key(select, false, 10, device = 3)
        assertEquals(emptyList<Out>(), chord.flush(4))
        assertEquals(listOf(Out.Key(select, true, 3), Out.Key(select, false, 3)), chord.flush(3))
        assertEquals(emptyList<Out>(), chord.tick(500))
    }

    @Test fun aChordWhoseFirstButtonWasAlreadyReleasedStillToggles() {
        chord.key(start, true, 0)
        chord.key(start, false, 30)
        assertEquals(listOf(Out.Toggle), chord.key(select, true, 60))
        assertEquals(emptyList<Out>(), chord.key(select, false, 120))
    }

    @Test fun startOnOnePadAndSelectOnAnotherDoNotToggle() {
        chord.key(start, true, 0, device = 1)
        assertEquals(emptyList<Out>(), chord.key(select, true, 20, device = 2))
        assertEquals(listOf(Out.Key(start, true, 1), Out.Key(select, true, 2)), chord.tick(200))
    }

    @Test fun aForgottenPadsWaitingPressIsDropped() {
        chord.key(start, true, 0, device = 1)
        chord.forget(1)
        assertNull(chord.deadline)
        assertEquals(emptyList<Out>(), chord.tick(500))
    }
}
