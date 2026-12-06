package com.phonelauncher.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.phonelauncher.app.R
import com.phonelauncher.core.model.LiveFrameStats
import com.phonelauncher.engine.controls.ControlColors
import com.phonelauncher.engine.controls.minecraftTypeface
import com.phonelauncher.engine.controls.withAlpha
import kotlin.math.roundToInt

/**
 * FPS and the last [LiveFrameStats.WINDOW] frame times as bars, with 16.7 and 33.3 ms guides, and the game's
 * Java heap in use once the launcher has a reading.
 * Plain Canvas drawing with every buffer allocated up front, so drawing allocates nothing.
 * It never takes focus or touches: the game underneath gets every event.
 */
@SuppressLint("ViewConstructor")
class FpsOverlayView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val widthPx = (WIDTH_DP * dp).roundToInt()
    private val heightPx = (HEIGHT_DP * dp).roundToInt()
    private val memoryLinePx = (MEMORY_LINE_DP * dp).roundToInt()
    private val pad = 8 * dp
    private val radius = 12 * dp

    private val colors = ControlColors.from(context)
    private val mcFont = minecraftTypeface(context)
    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(colors.surfaceHigh, 0.88f) }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.onSurface
        textSize = 20 * dp
        typeface = mcFont
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.onSurfaceVariant
        textSize = 11 * dp
        typeface = mcFont
    }
    private val barPaint = Paint().apply {
        color = colors.secondary
        alpha = 170
        strokeWidth = 1.5f * dp
    }
    private val slowPaint = Paint().apply {
        color = colors.error
        strokeWidth = 1.5f * dp
    }
    private val guidePaint = Paint().apply {
        color = withAlpha(colors.onSurfaceVariant, 0.8f)
        strokeWidth = 1 * dp
    }
    private val guideLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.onSurfaceVariant
        textSize = 9 * dp
        textAlign = Paint.Align.RIGHT
        typeface = mcFont
    }
    private val label = context.getString(R.string.overlay_fps_label)
    private val memoryLabel = context.getString(R.string.overlay_memory_label)
    private val megabytes = context.getString(R.string.overlay_megabytes)
    private val memory = CharArray(memoryLabel.length + megabytes.length + 17)
    private var memoryCount = 0

    private val frameMs = FloatArray(LiveFrameStats.WINDOW)
    private var frameCount = 0
    private val digits = CharArray(6)
    private var digitCount = 0
    private val bars = FloatArray(LiveFrameStats.WINDOW * 4)
    private val slowBars = FloatArray(LiveFrameStats.WINDOW * 4)
    private val box = RectF()

    init {
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        outlineProvider = null
        setFps(0f)
    }

    /** Copies [stats] into this view's own buffers and redraws. Call on the main thread. */
    fun show(stats: LiveFrameStats) {
        val src = stats.recentFrameMs
        val n = minOf(src.size, frameMs.size)
        System.arraycopy(src, src.size - n, frameMs, 0, n)
        frameCount = n
        setFps(stats.fps)
        val prevW = measuredWidth
        val hadMemory = memoryCount > 0
        setMemory(stats.heapUsedBytes, stats.heapMaxBytes)
        if (hadMemory != (memoryCount > 0) || (memoryCount > 0 && desiredWidth() != prevW)) requestLayout()
        invalidate()
    }

    private fun desiredWidth(): Int {
        val memW = if (memoryCount > 0) kotlin.math.ceil((labelPaint.measureText(memory, 0, memoryCount) + 2 * pad).toDouble()).toInt() else 0
        return maxOf(widthPx, memW)
    }

    /** "Memory 312 / 1434 MB", built in place. */
    private fun setMemory(used: Long, max: Long) {
        if (used < 0 || max <= 0) {
            memoryCount = 0
            return
        }
        var n = 0
        for (c in memoryLabel) memory[n++] = c
        memory[n++] = ' '
        n = putInt(memory, n, (used / MB).toInt())
        memory[n++] = ' '; memory[n++] = '/'; memory[n++] = ' '
        n = putInt(memory, n, (max / MB).toInt())
        memory[n++] = ' '
        for (c in megabytes) memory[n++] = c
        memoryCount = n
    }

    private fun putInt(out: CharArray, at: Int, value: Int): Int {
        var v = value.coerceIn(0, 999_999)
        var len = 1
        var t = v
        while (t >= 10) { t /= 10; len++ }
        for (i in len - 1 downTo 0) {
            out[at + i] = '0' + v % 10
            v /= 10
        }
        return at + len
    }

    private fun setFps(fps: Float) {
        var v = (if (fps.isFinite()) fps.roundToInt() else 0).coerceIn(0, 99_999)
        var i = digits.size
        do {
            digits[--i] = '0' + v % 10
            v /= 10
        } while (v > 0)
        digitCount = digits.size - i
        System.arraycopy(digits, i, digits, 0, digitCount)
    }

    /** Includes the shown FPS and memory line so `dumpsys activity top`, which prints each view's toString, shows them. */
    override fun toString(): String = "${super.toString()} fps=${String(digits, 0, digitCount)} memory=${String(memory, 0, memoryCount)}"

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(desiredWidth(), heightPx + if (memoryCount > 0) memoryLinePx else 0)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(0f, 0f, w, h)
        canvas.drawRoundRect(box, radius, radius, background)

        val baseline = pad - numberPaint.ascent()
        canvas.drawText(digits, 0, digitCount, pad, baseline, numberPaint)
        canvas.drawText(label, pad + numberPaint.measureText(digits, 0, digitCount) + 4 * dp, baseline, labelPaint)

        val top = baseline + numberPaint.descent() + 2 * dp
        val bottom = h - pad - if (memoryCount > 0) memoryLinePx else 0
        if (memoryCount > 0) canvas.drawText(memory, 0, memoryCount, pad, h - pad - labelPaint.descent(), labelPaint)
        val left = pad
        val right = w - pad - 16 * dp
        val graphH = bottom - top
        fun y(ms: Float) = bottom - (ms / GRAPH_MAX_MS).coerceIn(0f, 1f) * graphH
        val step = (right - left) / LiveFrameStats.WINDOW
        val strokeW = minOf(1.5f * dp, step * 0.95f)
        barPaint.strokeWidth = strokeW
        slowPaint.strokeWidth = strokeW
        val first = LiveFrameStats.WINDOW - frameCount
        var nb = 0
        var ns = 0
        for (i in 0 until frameCount) {
            val ms = frameMs[i]
            val x = left + (first + i + 0.5f) * step
            if (ms > GUIDE_30_MS) {
                slowBars[ns++] = x; slowBars[ns++] = bottom; slowBars[ns++] = x; slowBars[ns++] = y(ms)
            } else {
                bars[nb++] = x; bars[nb++] = bottom; bars[nb++] = x; bars[nb++] = y(ms)
            }
        }
        if (nb > 0) canvas.drawLines(bars, 0, nb, barPaint)
        if (ns > 0) canvas.drawLines(slowBars, 0, ns, slowPaint)
        val labelShift = -(guideLabelPaint.ascent() + guideLabelPaint.descent()) / 2
        canvas.drawLine(left, y(GUIDE_60_MS), right, y(GUIDE_60_MS), guidePaint)
        canvas.drawText(GUIDE_60_LABEL, w - pad, y(GUIDE_60_MS) + labelShift, guideLabelPaint)
        canvas.drawLine(left, y(GUIDE_30_MS), right, y(GUIDE_30_MS), guidePaint)
        canvas.drawText(GUIDE_30_LABEL, w - pad, y(GUIDE_30_MS) + labelShift, guideLabelPaint)
    }

    companion object {
        const val WIDTH_DP = 136
        const val HEIGHT_DP = 84
        const val MEMORY_LINE_DP = 16
        private const val MB = 1024L * 1024
        const val GUIDE_60_MS = 16.7f
        const val GUIDE_30_MS = 33.3f
        const val GRAPH_MAX_MS = 50f
        private const val GUIDE_60_LABEL = "60"
        private const val GUIDE_30_LABEL = "30"
    }
}
