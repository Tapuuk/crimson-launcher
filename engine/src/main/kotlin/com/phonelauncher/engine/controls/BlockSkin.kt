package com.phonelauncher.engine.controls

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The in-game buttons' default look, after Bedrock's touch controls: a light grey square with a dark one-texel
 * border, cut corners, a darker band along the bottom that the face sinks into when pressed, and a dark pixel
 * glyph. A button is about 20 texels across and every texel is a whole number of device pixels. All art is our own.
 */
object BlockSkin {
    const val TEXELS = 20
    private const val FACE = 0xC6C6C6
    const val FACE_DEFAULT = FACE
    private const val FACE_PRESSED = 0xEDEDED
    private const val BAND = 0x8B8B8B
    private const val BORDER = 0x2B2B2B
    private const val GLYPH = 0x383838
    private const val GLYPH_LIGHT = 0xF2F2F2

    private val paint = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private val smooth = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val box = RectF()
    private val shapeBox = RectF()

    /** Sets the typeface used for text labels drawn on square pixel buttons. */
    fun setTypeface(tf: Typeface) {
        text.typeface = tf
    }

    /** Device pixels per texel for a control [size] px across. */
    fun texel(size: Float): Float = max(1f, floor(size / TEXELS))

    /** [color] replaces the grey face as 0xRRGGBB; the band, the pressed face and the glyph follow it. */
    fun drawButton(
        canvas: Canvas, r: RectF, icon: ControlKeys.Icon?, label: String?, pressed: Boolean, opacity: Float, color: Int? = null,
        shape: ButtonShape = ButtonShape.SQUARE,
    ) = draw(canvas, r, icon?.let(Glyphs::of), label, pressed, opacity, color?.let(::shades) ?: DEFAULT, shape)

    /** Face, pressed face, band and glyph colors for a face of [rgb]. */
    class Shades(val face: Int, val pressed: Int, val band: Int, val glyph: Int)

    private val DEFAULT = Shades(FACE, FACE_PRESSED, BAND, GLYPH)

    fun shades(rgb: Int): Shades {
        val c = rgb and 0xFFFFFF
        val glyph = listOf(GLYPH, GLYPH_LIGHT).maxBy { contrast(c, it) }
        return Shades(c, mix(c, 0xFFFFFF, 0.35f), mix(c, 0x000000, 0.3f), glyph)
    }

    fun contrast(a: Int, b: Int): Float {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** Relative luminance of [rgb], 0 to 1. */
    fun luminance(rgb: Int): Float {
        fun ch(v: Int): Float = (v / 255f).let { if (it <= 0.03928f) it / 12.92f else Math.pow(((it + 0.055f) / 1.055f).toDouble(), 2.4).toFloat() }
        return 0.2126f * ch(rgb shr 16 and 0xFF) + 0.7152f * ch(rgb shr 8 and 0xFF) + 0.0722f * ch(rgb and 0xFF)
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = ((a shr shift and 0xFF) * (1 - t) + (b shr shift and 0xFF) * t).roundToInt() shl shift
        return ch(16) or ch(8) or ch(0)
    }

    private fun draw(
        canvas: Canvas, r: RectF, glyph: PixelGlyph?, label: String?, pressed: Boolean, opacity: Float, shades: Shades = DEFAULT,
        shape: ButtonShape = ButtonShape.SQUARE,
    ) {
        val t = texel(min(r.width(), r.height()))
        val l = r.left.roundToInt().toFloat()
        val top = r.top.roundToInt().toFloat()
        val right = r.right.roundToInt().toFloat()
        val bottom = r.bottom.roundToInt().toFloat()
        val sink = if (pressed) 2 * t else 0f
        val face = withAlpha(if (pressed) shades.pressed else shades.face, opacity)
        if (shape == ButtonShape.SQUARE) {
            frame(canvas, l, top, right, bottom, t, opacity)
            paint.color = withAlpha(shades.band, opacity)
            canvas.drawRect(l + t, top + t, right - t, bottom - t, paint)
            paint.color = face
            canvas.drawRect(l + t, top + t + sink, right - t, bottom - t - 2 * t + sink, paint)
        } else {
            rounded(canvas, shape, l, top, right, bottom, withAlpha(BORDER, min(1f, opacity * 1.2f)))
            rounded(canvas, shape, l + t, top + t, right - t, bottom - t, withAlpha(shades.band, opacity))
            rounded(canvas, shape, l + t, top + t + sink, right - t, bottom - 3 * t + sink, face)
        }
        val cx = (l + right) / 2f
        val cy = (top + bottom) / 2f - t + sink
        if (glyph != null) {
            paint.color = withAlpha(shades.glyph, min(1f, opacity * 1.3f))
            glyph.draw(canvas, cx, cy, t, paint)
        } else if (label != null) {
            text.color = withAlpha(shades.glyph, min(1f, opacity * 1.3f))
            text.textSize = min((bottom - top) * 0.40f, 10 * t)
            val maxW = right - l - 4 * t
            val w = text.measureText(label)
            if (w > maxW && w > 0f) text.textSize *= maxW / w
            canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2f, text)
        }
    }

    /** A joystick: a faint square base and a button-like knob half its size at ([kx], [ky]), with a padlock on it for [lock]. */
    fun drawStick(canvas: Canvas, r: RectF, kx: Float, ky: Float, pressed: Boolean, opacity: Float, lock: Boolean = false) {
        val t = texel(r.width() / 2f)
        val l = r.left.roundToInt().toFloat()
        val top = r.top.roundToInt().toFloat()
        val right = r.right.roundToInt().toFloat()
        val bottom = r.bottom.roundToInt().toFloat()
        frame(canvas, l, top, right, bottom, t, opacity)
        paint.color = withAlpha(FACE, opacity * 0.35f)
        canvas.drawRect(l + t, top + t, right - t, bottom - t, paint)
        val half = (right - l) / 4f
        box.set(kx - half, ky - half, kx + half, ky + half)
        draw(canvas, box, if (lock) Glyphs.LOCK else null, null, pressed, opacity)
    }

    /** A smooth [ButtonShape.ROUNDED] or [ButtonShape.CIRCLE] fill; a circle on a wide button becomes a pill. */
    private fun rounded(canvas: Canvas, shape: ButtonShape, l: Float, top: Float, right: Float, bottom: Float, color: Int) {
        val side = min(right - l, bottom - top)
        if (side <= 0f) return
        val radius = if (shape == ButtonShape.CIRCLE) side / 2f else side / 4f
        smooth.color = color
        shapeBox.set(l, top, right, bottom)
        canvas.drawRoundRect(shapeBox, radius, radius, smooth)
    }

    /** A dark one-texel outline with its corner texels cut away. */
    private fun frame(canvas: Canvas, l: Float, top: Float, right: Float, bottom: Float, t: Float, opacity: Float) {
        paint.color = withAlpha(BORDER, min(1f, opacity * 1.2f))
        canvas.drawRect(l + t, top, right - t, top + t, paint)
        canvas.drawRect(l + t, bottom - t, right - t, bottom, paint)
        canvas.drawRect(l, top + t, l + t, bottom - t, paint)
        canvas.drawRect(right - t, top + t, right, bottom - t, paint)
    }

    /** Pixel glyphs drawn for this launcher, on grids up to 12 texels across. */
    object Glyphs {
        val JUMP = PixelGlyph(
            "....##....",
            "...####...",
            "..######..",
            ".########.",
            "##########",
            "...####...",
            "...####...",
            "...####...",
            "..........",
            "##########",
        )
        val SNEAK = PixelGlyph(
            "...####...",
            "...####...",
            "...####...",
            "##########",
            ".########.",
            "..######..",
            "...####...",
            "....##....",
            "..........",
            "##########",
        )
        val SPRINT = PixelGlyph(
            "###..###...",
            ".###..###..",
            "..###..###.",
            "...###..###",
            "..###..###.",
            ".###..###..",
            "###..###...",
        )
        val ATTACK = PixelGlyph(
            "..........##",
            ".........###",
            "........###.",
            ".......###..",
            "......###...",
            ".#...###....",
            ".##.###.....",
            "..####......",
            "..###.......",
            ".##.##......",
            "##...##.....",
            "#...........",
        )
        val USE = PixelGlyph(
            ".....##.....",
            ".....##.....",
            ".....##.....",
            "............",
            "............",
            "###......###",
            "###......###",
            "............",
            "............",
            ".....##.....",
            ".....##.....",
            ".....##.....",
        )
        val MORE = PixelGlyph(
            "##..##..##",
            "##..##..##",
        )
        val CHAT = PixelGlyph(
            ".##########.",
            "#..........#",
            "#.##.##.##.#",
            "#..........#",
            ".####.#####.",
            "....#.#.....",
            "....##......",
        )
        val PAUSE = PixelGlyph(
            "##########",
            "##########",
            "..........",
            "##########",
            "##########",
            "..........",
            "##########",
            "##########",
        )
        val CAMERA = PixelGlyph(
            "...######...",
            ".##......##.",
            "#....##....#",
            "#...####...#",
            "#....##....#",
            ".##......##.",
            "...######...",
        )
        val KEYBOARD = PixelGlyph(
            "############",
            "#..........#",
            "#.#.#.#.#..#",
            "#..........#",
            "#..#.#.#.#.#",
            "#..........#",
            "#..######..#",
            "#..........#",
            "############",
        )
        val MENU = PixelGlyph(
            "..##......",
            "##########",
            "..##......",
            "..........",
            "......##..",
            "##########",
            "......##..",
            "..........",
            "...##.....",
            "##########",
            "...##.....",
        )
        val DROP = PixelGlyph(
            "....##....",
            "....##....",
            "....##....",
            "..######..",
            "...####...",
            "....##....",
            "..........",
            "##......##",
            "##########",
        )

        val HIDE = PixelGlyph(
            "#..........#",
            ".#.######..#",
            "..#......#..",
            "#..#.##...#.",
            "#...###....#",
            "#....##....#",
            ".#....#..#..",
            "..######.#..",
            "..........#.",
            "...........#",
        )
        val POINTER = PixelGlyph(
            "#.......",
            "##......",
            "#.#.....",
            "#..#....",
            "#...#...",
            "#....#..",
            "#.....#.",
            "#..####.",
            "#.#.....",
            "##......",
            "#.......",
        )
        val LOCK = PixelGlyph(
            "...####...",
            "..#....#..",
            "..#....#..",
            "..#....#..",
            "##########",
            "##########",
            "####..####",
            "####..####",
            "##########",
            "##########",
        )
        val CLOSE = PixelGlyph(
            "##......##",
            "###....###",
            ".###..###.",
            "..######..",
            "...####...",
            "...####...",
            "..######..",
            ".###..###.",
            "###....###",
            "##......##",
        )

        fun of(icon: ControlKeys.Icon): PixelGlyph = when (icon) {
            ControlKeys.Icon.JUMP -> JUMP
            ControlKeys.Icon.SNEAK -> SNEAK
            ControlKeys.Icon.SPRINT -> SPRINT
            ControlKeys.Icon.INVENTORY -> MORE
            ControlKeys.Icon.CHAT -> CHAT
            ControlKeys.Icon.PAUSE -> PAUSE
            ControlKeys.Icon.DROP -> DROP
            ControlKeys.Icon.CAMERA -> CAMERA
            ControlKeys.Icon.KEYBOARD -> KEYBOARD
            ControlKeys.Icon.MENU -> MENU
            ControlKeys.Icon.ATTACK -> ATTACK
            ControlKeys.Icon.USE -> USE
            ControlKeys.Icon.HIDE -> HIDE
            ControlKeys.Icon.POINTER -> POINTER
            ControlKeys.Icon.CLOSE -> CLOSE
        }
    }
}
