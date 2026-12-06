package com.phonelauncher.engine.controls

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.res.ResourcesCompat
import com.phonelauncher.engine.R
import kotlin.math.roundToInt

/**
 * The overlay's colors, from the launcher's theme: Crimson by default, and the system's dynamic dark scheme when
 * the launcher follows the system (Material's baseline dark scheme before Android 12). The game is always dark
 * behind the controls. The choice is read from the `launcher_theme` mirror file the launcher keeps in step.
 */
class ControlColors(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val surface: Int,
    val surfaceHigh: Int,
    val surfaceHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val secondary: Int,
    val error: Int,
) {
    companion object {
        /** The launcher's own file for "Follow system"; MainActivity writes it, and a missing one means Crimson. */
        private const val THEME_FILE = "launcher_theme"
        private const val FOLLOW_KEY = "follow_system"

        fun from(context: Context): ControlColors {
            val follow = context.getSharedPreferences(THEME_FILE, Context.MODE_PRIVATE).getBoolean(FOLLOW_KEY, false)
            if (!follow) return crimson
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return baseline
            val c = { id: Int -> context.getColor(id) }
            return ControlColors(
                primary = c(android.R.color.system_accent1_200),
                onPrimary = c(android.R.color.system_accent1_800),
                primaryContainer = c(android.R.color.system_accent1_700),
                onPrimaryContainer = c(android.R.color.system_accent1_100),
                secondaryContainer = c(android.R.color.system_accent2_700),
                onSecondaryContainer = c(android.R.color.system_accent2_100),
                surface = c(android.R.color.system_neutral1_900),
                surfaceHigh = c(android.R.color.system_neutral1_800),
                surfaceHighest = c(android.R.color.system_neutral1_700),
                onSurface = c(android.R.color.system_neutral1_100),
                onSurfaceVariant = c(android.R.color.system_neutral2_200),
                outline = c(android.R.color.system_neutral2_400),
                secondary = c(android.R.color.system_accent2_200),
                error = 0xFFF2B8B5.toInt(),
            )
        }

        private val crimson = ControlColors(
            primary = 0xFFBD3031.toInt(), onPrimary = 0xFFFFFFFF.toInt(),
            primaryContainer = 0xFF5A1517.toInt(), onPrimaryContainer = 0xFFFFD9D6.toInt(),
            secondaryContainer = 0xFF123F3A.toInt(), onSecondaryContainer = 0xFF9FF2DB.toInt(),
            surface = 0xFF160F10.toInt(), surfaceHigh = 0xFF36292A.toInt(), surfaceHighest = 0xFF423435.toInt(),
            onSurface = 0xFFF3E3E2.toInt(), onSurfaceVariant = 0xFFCDB7B5.toInt(), outline = 0xFF8D7775.toInt(),
            secondary = 0xFF6FD9BE.toInt(), error = 0xFFFFB68A.toInt(),
        )

        private val baseline = ControlColors(
            primary = 0xFFD0BCFF.toInt(), onPrimary = 0xFF381E72.toInt(),
            primaryContainer = 0xFF4F378B.toInt(), onPrimaryContainer = 0xFFEADDFF.toInt(),
            secondaryContainer = 0xFF4A4458.toInt(), onSecondaryContainer = 0xFFE8DEF8.toInt(),
            surface = 0xFF141218.toInt(), surfaceHigh = 0xFF2B2930.toInt(), surfaceHighest = 0xFF36343B.toInt(),
            onSurface = 0xFFE6E0E9.toInt(), onSurfaceVariant = 0xFFCAC4D0.toInt(), outline = 0xFF938F99.toInt(),
            secondary = 0xFFCCC2DC.toInt(), error = 0xFFF2B8B5.toInt(),
        )
    }
}

fun withAlpha(color: Int, alpha: Float): Int = (color and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

/** System font in medium weight for labels, following the user's font choice. */
fun labelTypeface(): Typeface =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT_BOLD

@Volatile
private var cachedMinecraftFont: Typeface? = null

/** Bundles Monocraft for all in-game UI text so pixel controls and menus stay legible on high-DPI screens. */
fun minecraftTypeface(context: Context): Typeface {
    cachedMinecraftFont?.let { return it }
    val loaded = runCatching { ResourcesCompat.getFont(context, R.font.monocraft) }.getOrNull()
    if (loaded != null) {
        cachedMinecraftFont = loaded
        return loaded
    }
    return Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
}

/** An M3 switch: filled track with a large checked thumb and checkmark when on, outlined track with a small thumb when off. */
class M3Switch(context: Context, private val colors: ControlColors) : android.view.View(context) {
    var checked = false
        set(value) {
            if (field == value) return
            field = value
            val target = if (value) 1f else 0f
            anim?.cancel()
            if (isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
                anim = ValueAnimator.ofFloat(thumbPos, target).apply {
                    duration = 150L
                    addUpdateListener { thumbPos = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else {
                thumbPos = target
                invalidate()
            }
            if (isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    private var thumbPos = 0f
    private var anim: ValueAnimator? = null
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    private val checkPath = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((52 * d).roundToInt(), (32 * d).roundToInt())

    override fun getAccessibilityClassName(): CharSequence = android.widget.Switch::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = checked
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        anim = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val r = 16 * d
        track.set(0f, 0f, 52 * d, 32 * d)
        paint.style = Paint.Style.FILL
        paint.color = if (checked) colors.primary else colors.surfaceHighest
        canvas.drawRoundRect(track, r, r, paint)
        if (!checked) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.color = colors.outline
            track.inset(d, d)
            canvas.drawRoundRect(track, r, r, paint)
        }
        val cx = (16 + 20 * thumbPos) * d
        val cy = 16 * d
        val thumbR = (8 + 4 * thumbPos) * d
        paint.style = Paint.Style.FILL
        paint.color = if (checked) colors.onPrimary else colors.outline
        canvas.drawCircle(cx, cy, thumbR, paint)
        if (checked && thumbPos > 0.5f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f * d
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = colors.primary
            checkPath.reset()
            checkPath.moveTo(cx - 4.5f * d, cy + 0.5f * d)
            checkPath.lineTo(cx - 1.5f * d, cy + 3.5f * d)
            checkPath.lineTo(cx + 4.5f * d, cy - 3f * d)
            canvas.drawPath(checkPath, paint)
        }
    }
}
