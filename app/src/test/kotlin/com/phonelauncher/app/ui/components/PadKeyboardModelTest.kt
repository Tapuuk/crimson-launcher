package com.phonelauncher.app.ui.components

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PadKeyboardModelTest {
    @Test
    fun everyRowFillsTheGrid() {
        for (page in PadPage.entries) {
            val rows = PadLayout.rows(page)
            assertEquals(5, rows.size)
            rows.forEachIndexed { i, row -> assertEquals("$page row $i", PadLayout.COLUMNS, row.sumOf { it.span }) }
        }
    }

    @Test
    fun lettersPageIsNumbersOverQwerty() {
        val rows = PadLayout.rows(PadPage.Letters)
        assertEquals("1234567890", rows[0].take(10).joinToString("") { it.text })
        assertEquals("qwertyuiop", rows[1].take(10).joinToString("") { it.text })
        assertEquals("asdfghjkl'", rows[2].take(10).joinToString("") { it.text })
        assertEquals(PadKeyKind.Backspace, rows[0].last().kind)
        assertEquals(PadKeyKind.Enter, rows[1].last().kind)
        assertEquals(
            listOf(PadKeyKind.Symbols, PadKeyKind.Shift, PadKeyKind.Space, PadKeyKind.Left, PadKeyKind.Right, PadKeyKind.Accents),
            rows[4].map { it.kind },
        )
    }

    @Test
    fun startsOnQAndTypesTheSelectedKey() {
        val m = PadKeyboardModel()
        assertEquals("q", m.selected.text)
        assertEquals(PadEdit.Type("q"), m.button(KeyEvent.KEYCODE_BUTTON_A))
    }

    @Test
    fun dpadMovesAndWrapsAround() {
        val m = PadKeyboardModel()
        m.button(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(PadKeyKind.Enter, m.selected.kind)
        m.button(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("q", m.selected.text)
        m.button(KeyEvent.KEYCODE_DPAD_UP)
        m.button(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(PadKeyKind.Symbols, m.selected.kind)
        m.button(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("1", m.selected.text)
    }

    @Test
    fun wideKeysKeepTheColumnGoingUpAndDown() {
        val m = PadKeyboardModel()
        repeat(5) { m.button(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("y", m.selected.text)
        repeat(3) { m.button(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(PadKeyKind.Space, m.selected.kind)
        m.button(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("n", m.selected.text)
        m.button(KeyEvent.KEYCODE_DPAD_DOWN)
        m.button(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(PadKeyKind.Left, m.selected.kind)
        m.button(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(".", m.selected.text)
    }

    @Test
    fun buttonsAreTheXboxShortcuts() {
        val m = PadKeyboardModel()
        assertEquals(PadEdit.Backspace, m.button(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(PadEdit.Type(" "), m.button(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(PadEdit.Left, m.button(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(PadEdit.Right, m.button(KeyEvent.KEYCODE_BUTTON_R1))
        assertEquals(PadEdit.Done, m.button(KeyEvent.KEYCODE_BUTTON_START))
        assertEquals(PadEdit.Close, m.button(KeyEvent.KEYCODE_BUTTON_B))
        assertNull(m.button(KeyEvent.KEYCODE_BUTTON_L2))
        assertEquals(PadPage.Symbols, m.page)
        m.button(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(PadPage.Letters, m.page)
    }

    @Test
    fun heldButtonsRepeatOnlyWhereThatMakesSense() {
        val m = PadKeyboardModel()
        assertEquals(PadEdit.Backspace, m.button(KeyEvent.KEYCODE_BUTTON_X, repeat = 3))
        assertNull(m.button(KeyEvent.KEYCODE_BUTTON_A, repeat = 1))
        assertNull(m.button(KeyEvent.KEYCODE_BUTTON_START, repeat = 1))
        assertNull(m.button(KeyEvent.KEYCODE_BUTTON_L2, repeat = 1))
        assertEquals(PadPage.Letters, m.page)
    }

    @Test
    fun shiftOnceThenCapsLockThenOff() {
        val m = PadKeyboardModel()
        m.button(KeyEvent.KEYCODE_BUTTON_THUMBL)
        assertEquals(PadShift.Once, m.shift)
        assertEquals(PadEdit.Type("Q"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(PadShift.Off, m.shift)
        assertEquals(PadEdit.Type("q"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        m.button(KeyEvent.KEYCODE_BUTTON_THUMBL)
        m.button(KeyEvent.KEYCODE_BUTTON_THUMBL)
        assertEquals(PadShift.Locked, m.shift)
        assertEquals(PadEdit.Type("Q"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(PadEdit.Type("Q"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        m.button(KeyEvent.KEYCODE_BUTTON_THUMBL)
        assertEquals(PadShift.Off, m.shift)
    }

    @Test
    fun accentsPageAndBack() {
        val m = PadKeyboardModel()
        m.press(PadKey(PadKeyKind.Accents))
        assertEquals(PadPage.Accents, m.page)
        assertEquals(PadEdit.Type("à"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        m.button(KeyEvent.KEYCODE_BUTTON_THUMBL)
        assertEquals(PadEdit.Type("À"), m.button(KeyEvent.KEYCODE_BUTTON_A))
        m.press(PadKey(PadKeyKind.Accents))
        assertEquals(PadPage.Letters, m.page)
    }

    @Test
    fun enterIsANewLineOnlyInAMultiLineField() {
        val one = PadKeyboardModel()
        one.button(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(PadEdit.Enter, one.button(KeyEvent.KEYCODE_BUTTON_A))
        val many = PadKeyboardModel(multiLine = true)
        many.button(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(PadEdit.Type("\n"), many.button(KeyEvent.KEYCODE_BUTTON_A))
    }

    @Test
    fun otherButtonsDoNothing() {
        val m = PadKeyboardModel()
        for (code in listOf(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_SELECT)) {
            assertNull(m.button(code))
        }
        assertEquals("q", m.selected.text)
    }
}
