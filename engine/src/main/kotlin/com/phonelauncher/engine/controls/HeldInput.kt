package com.phonelauncher.engine.controls

/**
 * Counts how many fingers hold each key and mouse button, so one is let go only when the last of them lifts. A
 * release of something not held is dropped.
 */
internal class HeldInput(private val out: InputSink) : InputSink by out {
    private val keys = HashMap<Int, Int>()
    private val buttons = HashMap<Int, Int>()

    override fun key(glfw: Int, down: Boolean) {
        if (count(keys, glfw, down)) out.key(glfw, down)
    }

    override fun mouse(button: Int, down: Boolean) {
        if (count(buttons, button, down)) out.mouse(button, down)
    }

    /** Lets go of everything still held, whoever holds it. */
    fun releaseAll() {
        keys.keys.forEach { out.key(it, false) }
        buttons.keys.forEach { out.mouse(it, false) }
        keys.clear()
        buttons.clear()
    }

    /** Whether the change reaches the game: the first press and the last release do. */
    private fun count(held: HashMap<Int, Int>, code: Int, down: Boolean): Boolean {
        val n = held[code] ?: 0
        if (down) {
            held[code] = n + 1
            return n == 0
        }
        if (n <= 1) held.remove(code) else held[code] = n - 1
        return n == 1
    }
}
