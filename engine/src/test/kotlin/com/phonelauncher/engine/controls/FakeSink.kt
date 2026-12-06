package com.phonelauncher.engine.controls

/** Records what the controls send, as short strings. */
class FakeSink(override var grabbing: Boolean = true) : InputSink {
    val events = ArrayList<String>()
    override fun key(glfw: Int, down: Boolean) { events += "key $glfw ${if (down) "down" else "up"}" }
    override fun mouse(button: Int, down: Boolean) { events += "mouse $button ${if (down) "down" else "up"}" }
    override fun cursorTo(x: Float, y: Float) { events += "to ${x.toInt()},${y.toInt()}" }
    override fun cursorBy(dx: Float, dy: Float) { events += "by ${dx.toInt()},${dy.toInt()}" }
    override fun scroll(amount: Float) { events += "scroll ${amount.toInt()}" }
    override fun char(c: Char) { events += "char $c" }
    fun take(): List<String> = events.toList().also { events.clear() }
}
