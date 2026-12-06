package com.phonelauncher.app

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Whether a game screenshot shows a drawn world: the health bar is up and the middle third of the screen is neither
 * flat nor black. A sky on its own, a black frame and a dirt loading screen fail; so does a frame with a HUD over a
 * black world. A dark spot such as the inside of a tree passes on its edges, and a close-up of one flat block, whose
 * texture is too coarse for edges, passes on its spread of brightness.
 */
object WorldPicture {
    const val MIN_DETAIL = 0.03f
    const val MIN_HEART_PIXELS = 200
    const val EDGE = 6
    const val MIN_MEAN = 20
    const val MIN_SPREAD = 12

    private fun luma(c: Int) = ((c shr 16 and 0xff) * 299 + (c shr 8 and 0xff) * 587 + (c and 0xff) * 114) / 1000

    private inline fun middleThird(width: Int, height: Int, each: (x: Int, y: Int) -> Unit) {
        for (y in height / 3 until height * 2 / 3 step 8) for (x in width / 3 until width * 2 / 3 - 4 step 8) each(x, y)
    }

    /** The share of sampled neighbours in the middle third that differ in brightness. [px] holds ARGB pixels row by row. */
    fun detail(width: Int, height: Int, px: IntArray): Float {
        var edges = 0
        var pairs = 0
        middleThird(width, height) { x, y ->
            pairs++
            if (abs(luma(px[y * width + x]) - luma(px[y * width + x + 4])) > EDGE) edges++
        }
        return edges.toFloat() / pairs
    }

    fun drawn(width: Int, height: Int, px: IntArray): Boolean {
        var hearts = 0
        for (y in height * 80 / 100 until height * 95 / 100 step 2) for (x in width * 30 / 100 until width * 70 / 100 step 2) {
            val c = px[y * width + x]
            if ((c shr 16 and 0xff) > 180 && (c shr 8 and 0xff) < 70 && (c and 0xff) < 70) hearts++
        }
        if (hearts < MIN_HEART_PIXELS) return false
        if (detail(width, height, px) >= MIN_DETAIL) return true
        var n = 0
        var sum = 0L
        var sumSquares = 0L
        middleThird(width, height) { x, y ->
            val l = luma(px[y * width + x])
            n++
            sum += l
            sumSquares += l.toLong() * l
        }
        val mean = sum.toDouble() / n
        val spread = sqrt(sumSquares.toDouble() / n - mean * mean)
        return mean >= MIN_MEAN && spread >= MIN_SPREAD
    }
}
