package com.phonelauncher.app.ui.components

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What one key of the controller keyboard does. */
enum class PadKeyKind { Char, Backspace, Enter, Space, Shift, Symbols, Accents, Left, Right }

/** One key, [span] grid columns wide. [text] is what a [PadKeyKind.Char] key types, lower case. */
data class PadKey(val kind: PadKeyKind, val text: String = "", val span: Int = 1)

enum class PadPage { Letters, Symbols, Accents }

enum class PadShift { Off, Once, Locked }

/** An edit the keyboard asks its field for. */
sealed interface PadEdit {
    data class Type(val text: String) : PadEdit
    data object Backspace : PadEdit
    data object Left : PadEdit
    data object Right : PadEdit
    data object Enter : PadEdit
    data object Done : PadEdit
    data object Close : PadEdit
}

/**
 * The key grid, laid out like the Xbox console keyboard: keys sit in straight columns so the D-pad moves in lines,
 * a number row on top, QWERTY below it, the action keys down the right edge and a bottom row with the page key,
 * Shift, Space and the cursor keys. Every row is [COLUMNS] wide.
 */
object PadLayout {
    const val COLUMNS = 11

    private fun chars(s: String) = s.split(' ').map { PadKey(PadKeyKind.Char, it) }

    private val backspace = PadKey(PadKeyKind.Backspace)
    private val enter = PadKey(PadKeyKind.Enter)

    private fun bottom(page: PadKey) = listOf(
        page,
        PadKey(PadKeyKind.Shift, span = 2),
        PadKey(PadKeyKind.Space, span = 4),
        PadKey(PadKeyKind.Left),
        PadKey(PadKeyKind.Right),
        PadKey(PadKeyKind.Accents),
    )

    private val letters = listOf(
        chars("1 2 3 4 5 6 7 8 9 0") + backspace,
        chars("q w e r t y u i o p") + enter,
        chars("a s d f g h j k l '") + PadKey(PadKeyKind.Char, "@"),
        chars("z x c v b n m , . ?") + PadKey(PadKeyKind.Char, "-"),
        bottom(PadKey(PadKeyKind.Symbols, "&123", span = 2)),
    )

    private val symbols = listOf(
        chars("1 2 3 4 5 6 7 8 9 0") + backspace,
        chars("! @ # $ % ^ & * ( )") + enter,
        chars("- _ = + [ ] { } \\ |") + PadKey(PadKeyKind.Char, "/"),
        chars("; : \" < > ~ ` , . ?") + PadKey(PadKeyKind.Char, "'"),
        bottom(PadKey(PadKeyKind.Symbols, "abc", span = 2)),
    )

    private val accents = listOf(
        chars("¡ ¿ « » € £ ¥ ° § ·") + backspace,
        chars("à á â ä ã å æ ç è é") + enter,
        chars("ê ë ì í î ï ñ ò ó ô") + PadKey(PadKeyKind.Char, "õ"),
        chars("ö ø œ ß ù ú û ü ý ÿ") + PadKey(PadKeyKind.Char, "ð"),
        bottom(PadKey(PadKeyKind.Symbols, "abc", span = 2)),
    )

    fun rows(page: PadPage): List<List<PadKey>> = when (page) {
        PadPage.Letters -> letters
        PadPage.Symbols -> symbols
        PadPage.Accents -> accents
    }

    /** The first grid column [key] of [row] covers. */
    fun start(row: List<PadKey>, index: Int): Int = row.take(index).sumOf { it.span }

    /** The index of the key in [row] that covers grid column [column]. */
    fun keyAt(row: List<PadKey>, column: Int): Int {
        var c = 0
        row.forEachIndexed { i, k ->
            c += k.span
            if (column < c) return i
        }
        return row.lastIndex
    }
}

/**
 * The controller keyboard's state: page, Shift, and which key is selected. [button] takes controller keys and returns
 * the edit to make, if any. The buttons follow the Xbox keyboard: A presses the key, X is Backspace, Y is Space, LB and
 * RB move the cursor, LT switches to symbols, the left stick click is Shift (twice for Caps Lock), Menu is done and
 * B closes the keyboard.
 */
class PadKeyboardModel(private val multiLine: Boolean = false) {
    var page by mutableStateOf(PadPage.Letters)
        private set
    var shift by mutableStateOf(PadShift.Off)
        private set
    var row by mutableIntStateOf(1)
        private set

    /** The grid column the selection keeps while moving up and down, so it comes back to the same column. */
    var column by mutableIntStateOf(0)
        private set

    val rows: List<List<PadKey>> get() = PadLayout.rows(page)
    val selectedIndex: Int get() = PadLayout.keyAt(rows[row], column)
    val selected: PadKey get() = rows[row][selectedIndex]

    /** The text a key types now, with Shift applied. */
    fun label(key: PadKey): String = if (shift != PadShift.Off && key.kind == PadKeyKind.Char) key.text.uppercase() else key.text

    fun select(row: Int, index: Int) {
        this.row = row.coerceIn(0, rows.lastIndex)
        column = PadLayout.start(rows[this.row], index.coerceIn(0, rows[this.row].lastIndex))
    }

    fun moveLeft() {
        val r = rows[row]
        val i = selectedIndex
        column = PadLayout.start(r, if (i == 0) r.lastIndex else i - 1)
    }

    fun moveRight() {
        val r = rows[row]
        val i = selectedIndex
        column = PadLayout.start(r, if (i == r.lastIndex) 0 else i + 1)
    }

    fun moveUp() {
        row = if (row == 0) rows.lastIndex else row - 1
    }

    fun moveDown() {
        row = if (row == rows.lastIndex) 0 else row + 1
    }

    /** Presses [key], as A does on the selected key. */
    fun press(key: PadKey = selected): PadEdit? = when (key.kind) {
        PadKeyKind.Char -> {
            val text = label(key)
            if (shift == PadShift.Once) shift = PadShift.Off
            PadEdit.Type(text)
        }
        PadKeyKind.Backspace -> PadEdit.Backspace
        PadKeyKind.Enter -> if (multiLine) PadEdit.Type("\n") else PadEdit.Enter
        PadKeyKind.Space -> PadEdit.Type(" ")
        PadKeyKind.Shift -> {
            shift = when (shift) {
                PadShift.Off -> PadShift.Once
                PadShift.Once -> PadShift.Locked
                PadShift.Locked -> PadShift.Off
            }
            null
        }
        PadKeyKind.Symbols -> {
            switchPage(if (page == PadPage.Letters) PadPage.Symbols else PadPage.Letters)
            null
        }
        PadKeyKind.Accents -> {
            switchPage(if (page == PadPage.Accents) PadPage.Letters else PadPage.Accents)
            null
        }
        PadKeyKind.Left -> PadEdit.Left
        PadKeyKind.Right -> PadEdit.Right
    }

    private fun switchPage(to: PadPage) {
        page = to
        row = row.coerceAtMost(rows.lastIndex)
    }

    /**
     * A controller key press ([KeyEvent.ACTION_DOWN], held repeats included). Returns the edit to make, or null when
     * the key only moved the selection, changed the page or does nothing on the keyboard.
     */
    fun button(keyCode: Int, repeat: Int = 0): PadEdit? {
        val first = repeat == 0
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { moveUp(); null }
            KeyEvent.KEYCODE_DPAD_DOWN -> { moveDown(); null }
            KeyEvent.KEYCODE_DPAD_LEFT -> { moveLeft(); null }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { moveRight(); null }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                val k = selected
                if (first || k.kind == PadKeyKind.Backspace || k.kind == PadKeyKind.Left || k.kind == PadKeyKind.Right) press(k) else null
            }
            KeyEvent.KEYCODE_BUTTON_X -> PadEdit.Backspace
            KeyEvent.KEYCODE_BUTTON_Y -> PadEdit.Type(" ")
            KeyEvent.KEYCODE_BUTTON_L1 -> PadEdit.Left
            KeyEvent.KEYCODE_BUTTON_R1 -> PadEdit.Right
            KeyEvent.KEYCODE_BUTTON_L2 -> if (first) press(PadKey(PadKeyKind.Symbols)) else null
            KeyEvent.KEYCODE_BUTTON_THUMBL -> if (first) press(PadKey(PadKeyKind.Shift)) else null
            KeyEvent.KEYCODE_BUTTON_START -> if (first) PadEdit.Done else null
            KeyEvent.KEYCODE_BUTTON_B -> if (first) PadEdit.Close else null
            else -> null
        }
    }
}
