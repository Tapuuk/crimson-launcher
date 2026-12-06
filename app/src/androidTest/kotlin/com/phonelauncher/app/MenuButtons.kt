package com.phonelauncher.app

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * Finds Minecraft's menu buttons in a screenshot by their outline: every version draws a button as a pure black
 * frame around a gray face, so a black run along the top whose left edge goes straight down to a black run along the
 * bottom, at a button's proportions, is a button. This holds at any GUI scale and window size.
 */
object MenuButtons {
    fun find(shot: Bitmap): List<Rect> {
        val w = shot.width
        val h = shot.height
        val px = IntArray(w * h).also { shot.getPixels(it, 0, w, 0, 0, w, h) }
        fun black(x: Int, y: Int): Boolean {
            val c = px[y * w + x]
            return (c shr 16 and 0xff) <= 10 && (c shr 8 and 0xff) <= 10 && (c and 0xff) <= 10
        }
        val minWidth = w * 3 / 100
        val found = mutableListOf<Rect>()
        for (y in 1 until h - 1) {
            var x = 0
            while (x < w) {
                if (!black(x, y)) { x++; continue }
                val x0 = x
                while (x < w && black(x, y)) x++
                val x1 = x - 1
                val width = x1 - x0 + 1
                if (width < minWidth || black((x0 + x1) / 2, y - 1)) continue
                var y1 = y
                while (y1 + 1 < h && black(x0, y1 + 1)) y1++
                val height = y1 - y + 1
                if (height < 12 || width < height * 7 / 2 || width > height * 13) continue
                if ((x0..x1 step 4).count { black(it, y1) } * 4 < width * 9 / 10) continue
                if (black((x0 + x1) / 2, (y + y1) / 2) && black((x0 + x1) / 2, (y + y1) / 2 + 1)) continue
                found += Rect(x0, y, x1 + 1, y1 + 1)
            }
        }
        return found
    }
}
