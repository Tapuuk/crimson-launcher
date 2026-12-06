package com.phonelauncher.engine.controls

import java.io.File

/** Where Minecraft draws the hotbar, so taps on it pick a slot. Sizes are in game window pixels. */
object Hotbar {
    private const val WIDTH = 182
    private const val HEIGHT = 22
    private const val SLOT = 20
    /** GUI pixels right of the hotbar that the offhand slot (29 wide) or the attack indicator (6 + 18) can take. */
    private const val CLEAR = 30

    /** Minecraft's GUI scale for a window, from the guiScale option (0 = auto). */
    fun guiScale(option: Int, w: Int, h: Int): Int {
        var i = 1
        while (i != option && i < w && i < h && w / (i + 1) >= 320 && h / (i + 1) >= 240) i++
        return i
    }

    /** The hotbar's left, top, right and bottom edges in window pixels. */
    fun bounds(w: Int, h: Int, scale: Int): FloatArray {
        val left = ((w / scale / 2 - WIDTH / 2) * scale).toFloat()
        val top = ((h / scale - HEIGHT) * scale).toFloat()
        return floatArrayOf(left, top, left + WIDTH * scale, top + HEIGHT * scale)
    }

    /**
     * A square as tall as the hotbar beside its right end, [gap] window pixels past the room Minecraft keeps there
     * for the offhand slot (left-handed players) and the attack indicator.
     */
    fun beside(bar: FloatArray, scale: Int, gap: Float): FloatArray {
        val left = bar[2] + CLEAR * scale + gap
        return floatArrayOf(left, bar[1], left + (bar[3] - bar[1]), bar[3])
    }

    /** The slot (0 to 8) under ([x], [y]), or null when the point is outside the hotbar. */
    fun slotAt(x: Float, y: Float, w: Int, h: Int, scale: Int): Int? {
        val left = (w / scale / 2 - WIDTH / 2) * scale
        val top = (h / scale - HEIGHT) * scale
        if (y < top || y > top + HEIGHT * scale || x < left || x >= left + WIDTH * scale) return null
        return ((x - left - scale) / (SLOT * scale)).toInt().coerceIn(0, 8)
    }

    /** The guiScale value in a game directory's options.txt, or 0 (auto). */
    fun readGuiScale(gameDir: File): Int = runCatching {
        File(gameDir, "options.txt").useLines { lines ->
            lines.firstOrNull { it.startsWith("guiScale:") }?.substringAfter(':')?.trim()?.toIntOrNull()
        }
    }.getOrNull() ?: 0
}
