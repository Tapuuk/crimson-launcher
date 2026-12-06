package com.phonelauncher.engine.controls

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads a PojavLauncher or Amethyst custom controls file (versions 1 to 8). Positions there are formulas over the
 * screen size in px, so they are worked out for the screen the layout is imported on, then anchored to the
 * nearest edge. Drawers and buttons without keys are left out and counted in [Result.skipped].
 */
object PojavLayoutImport {
    data class Result(val layout: ControlLayout, val imported: Int, val skipped: Int)

    fun read(text: String, screenW: Float, screenH: Float, density: Float): Result {
        val root = Json.parseToJsonElement(text).jsonObject
        val buttons = root["mControlDataList"]?.jsonArray.orEmpty()
        val sticks = root["mJoystickDataList"]?.jsonArray.orEmpty()
        val drawers = root["mDrawerDataList"]?.jsonArray.orEmpty()
        require(buttons.isNotEmpty() || sticks.isNotEmpty()) { "Not a controls layout" }
        val sizeScale = root.float("scaledAt")?.let { 100f / it }?.takeIf { it.isFinite() && it > 0f } ?: 1f
        var skipped = drawers.size
        val out = ArrayList<ControlButton>()
        buttons.forEachIndexed { i, el ->
            val b = convert(el.jsonObject, "pojav$i", ControlKind.BUTTON, screenW, screenH, density, sizeScale)
            if (b == null) skipped++ else out += b
        }
        sticks.forEachIndexed { i, el ->
            val b = convert(el.jsonObject, "pojavstick$i", ControlKind.JOYSTICK, screenW, screenH, density, sizeScale)
            if (b == null) skipped++ else out += b
        }
        return Result(ControlLayout(buttons = out).normalized(), out.size, skipped)
    }

    private fun convert(
        o: JsonObject, id: String, kind: ControlKind, screenW: Float, screenH: Float, density: Float, sizeScale: Float,
    ): ControlButton? {
        val wRaw = (o.float("width") ?: 50f) * sizeScale
        val hRaw = (o.float("height") ?: 50f) * sizeScale
        if (!wRaw.isFinite() || !hRaw.isFinite() || wRaw <= 0f || hRaw <= 0f) return null
        val wDp = wRaw.coerceIn(ControlsView.MIN_SIZE, ControlsView.MAX_SIZE)
        val hDp = hRaw.coerceIn(ControlsView.MIN_SIZE, ControlsView.MAX_SIZE)
        val keys = (o["keycodes"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.intOrNull }.filter { it != ControlKeys.NONE }
        if (kind == ControlKind.BUTTON && keys.isEmpty()) return null
        val wPx = wDp * density
        val hPx = hDp * density
        val vars = mapOf(
            "right" to screenW - wPx, "bottom" to screenH - hPx, "width" to wPx, "height" to hPx,
            "screen_width" to screenW, "screen_height" to screenH, "preferred_scale" to 100f,
            "top" to 0f, "left" to 0f, "margin" to (2 * density).toInt().toFloat(),
        )
        val left = position(o, "dynamicX", "x", vars, density) ?: return null
        val top = position(o, "dynamicY", "y", vars, density) ?: return null
        if (!left.isFinite() || !top.isFinite()) return null
        val name = o["name"]?.jsonPrimitive?.contentOrNullSafe()
        val forwardLock = kind == ControlKind.JOYSTICK && o.bool("forwardLock") == true
        val base = ControlButton(
            id = id,
            keys = if (kind == ControlKind.JOYSTICK) emptyList() else keys,
            kind = kind,
            width = wDp,
            height = if (kind == ControlKind.JOYSTICK) wDp else hDp,
            opacity = (o.float("opacity")?.takeIf { it.isFinite() } ?: 1f).coerceIn(0.1f, 1f),
            toggle = o.bool("isToggle") ?: false,
            showInGame = o.bool("displayInGame") ?: true,
            showInMenus = o.bool("displayInMenu") ?: false,
            label = name?.takeIf { kind == ControlKind.BUTTON && it.isNotBlank() },
            passThrough = kind == ControlKind.BUTTON && o.bool("passThruEnabled") == true,
            forwardLock = forwardLock,
            swipeable = kind == ControlKind.BUTTON && o.bool("isSwipeable") == true,
            color = color(o).takeIf { kind == ControlKind.BUTTON },
        )
        val l = left.coerceIn(0f, (screenW - wPx).coerceAtLeast(0f))
        val t = top.coerceIn(0f, (screenH - hPx).coerceAtLeast(0f))
        return base.movedTo(l, t, screenW, screenH, density)
    }

    /**
     * A button's own background as 0xRRGGBB. Pojav's default, translucent black, and fully clear ones keep our grey
     * face, so only colors someone picked come over.
     */
    private fun color(o: JsonObject): Int? {
        val argb = o["bgColor"]?.jsonPrimitive?.longOrNull?.toInt() ?: return null
        if (argb == POJAV_DEFAULT_BG || argb ushr 24 == 0) return null
        return argb and 0xFFFFFF
    }

    private const val POJAV_DEFAULT_BG = 0x4D000000

    private fun position(o: JsonObject, dynamicKey: String, plainKey: String, vars: Map<String, Float>, density: Float): Float? {
        val formula = o[dynamicKey]?.jsonPrimitive?.contentOrNullSafe()
        if (!formula.isNullOrBlank()) {
            var s: String = formula
            for ((k, v) in vars) s = s.replace("\${$k}", v.toString())
            return runCatching { Formula(s, density).evaluate() }.getOrNull()
        }
        return o.float(plainKey)
    }

    private fun JsonObject.float(key: String): Float? = this[key]?.jsonPrimitive?.floatOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull
    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? = if (isString) content else null
    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    /** exp4j's arithmetic as Pojav layouts use it: + - * / % ^, parentheses, a few functions, and dp() and px(). */
    internal class Formula(private val text: String, private val density: Float) {
        private var i = 0

        fun evaluate(): Float {
            val v = sum()
            skip()
            require(i == text.length) { "Unexpected '${text[i]}' at $i in $text" }
            return v.toFloat()
        }

        private fun sum(): Double {
            var v = product()
            while (true) {
                skip()
                v = when (peek()) {
                    '+' -> { i++; v + product() }
                    '-' -> { i++; v - product() }
                    else -> return v
                }
            }
        }

        private fun product(): Double {
            var v = unary()
            while (true) {
                skip()
                v = when (peek()) {
                    '*' -> { i++; v * unary() }
                    '/' -> { i++; v / unary() }
                    '%' -> { i++; v % unary() }
                    else -> return v
                }
            }
        }

        private fun unary(): Double {
            skip()
            return when (peek()) {
                '-' -> { i++; -unary() }
                '+' -> { i++; unary() }
                else -> power()
            }
        }

        private fun power(): Double {
            val base = atom()
            skip()
            if (peek() != '^') return base
            i++
            return Math.pow(base, unary())
        }

        private fun atom(): Double {
            skip()
            val c = peek()
            if (c == '(') {
                i++
                val v = sum()
                expect(')')
                return v
            }
            if (c != null && c.isLetter()) {
                val start = i
                while (peek()?.isLetter() == true) i++
                val fn = text.substring(start, i)
                expect('(')
                val arg = sum()
                expect(')')
                return when (fn) {
                    "dp" -> arg / density
                    "px" -> arg * density
                    "abs" -> Math.abs(arg)
                    "sqrt" -> Math.sqrt(arg)
                    "floor" -> Math.floor(arg)
                    "ceil" -> Math.ceil(arg)
                    else -> error("Unknown function $fn")
                }
            }
            val start = i
            while (peek()?.let { it.isDigit() || it == '.' || it == 'E' || it == 'e' } == true ||
                (i > start && (text[i - 1] == 'E' || text[i - 1] == 'e') && peek() == '-')) i++
            require(i > start) { "Expected a number at $start in $text" }
            return text.substring(start, i).toDouble()
        }

        private fun expect(c: Char) {
            skip()
            require(peek() == c) { "Expected '$c' at $i in $text" }
            i++
        }

        private fun skip() {
            while (peek()?.isWhitespace() == true) i++
        }

        private fun peek(): Char? = text.getOrNull(i)
    }
}
