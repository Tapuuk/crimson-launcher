package com.phonelauncher.engine.controls

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A glyph drawn from a grid of cells ('#' set, anything else clear). Each cell is a whole number of device pixels
 * and the glyph lands on the pixel grid, so it stays sharp at every density.
 */
class PixelGlyph(vararg rows: String) {
    val columns = rows.maxOf { it.length }
    val rowCount = rows.size

    /** Runs of set cells per row, as (row, first column, last column exclusive). */
    internal val runs: List<IntArray> = buildList {
        rows.forEachIndexed { r, row ->
            var c = 0
            while (c < row.length) {
                if (row[c] != '#') { c++; continue }
                val start = c
                while (c < row.length && row[c] == '#') c++
                add(intArrayOf(r, start, c))
            }
        }
    }

    /** The cell size in whole pixels for a glyph at most [size] px across, never below one pixel. */
    fun cell(size: Float): Float = max(1f, floor(size / max(columns, rowCount)))

    /** Draws the glyph centered on ([cx], [cy]) with cells of [cell] px; [paint] should not anti-alias. */
    fun draw(canvas: Canvas, cx: Float, cy: Float, cell: Float, paint: Paint) {
        val left = (cx - cell * columns / 2f).roundToInt().toFloat()
        val top = (cy - cell * rowCount / 2f).roundToInt().toFloat()
        for (run in runs) {
            val t = top + run[0] * cell
            canvas.drawRect(left + run[1] * cell, t, left + run[2] * cell, t + cell, paint)
        }
    }
}
