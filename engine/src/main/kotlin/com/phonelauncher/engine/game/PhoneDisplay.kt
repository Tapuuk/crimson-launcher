package com.phonelauncher.engine.game

import android.app.Activity
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.phonelauncher.core.model.DisplayConfig

/** Sets up the game window for phone play: notch, refresh rate and sustained performance mode. */
object PhoneDisplay {
    private const val TAG = "PlGame"

    /** One display mode, as [android.view.Display.Mode] describes it. */
    data class Mode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

    /** [game] is the content view holding the picture and the touch controls, so both keep clear of the notch together. */
    fun apply(activity: Activity, display: DisplayConfig, game: View) {
        val window = activity.window
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        // From Android 15 every cutout mode is drawn edge to edge, so keeping the notch clear is a margin on the game.
        if (!display.drawUnderCutout) {
            ViewCompat.setOnApplyWindowInsetsListener(game.parent as View) { _, insets ->
                val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
                (game.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.leftMargin != cut.left || lp.topMargin != cut.top || lp.rightMargin != cut.right || lp.bottomMargin != cut.bottom) {
                        lp.setMargins(cut.left, cut.top, cut.right, cut.bottom)
                        game.layoutParams = lp
                    }
                }
                insets.inset(cut.left, cut.top, cut.right, cut.bottom)
            }
        }
        @Suppress("DEPRECATION")
        val current = (if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay) ?: return
        val modes = current.supportedModes.map { Mode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val m = current.mode
        // TODO(device-test): with a 60 FPS limit on a 120 Hz phone, dumpsys SurfaceFlinger should report 60.
        refreshMode(modes, Mode(m.modeId, m.physicalWidth, m.physicalHeight, m.refreshRate), display.maxFps)?.let { mode ->
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = mode.id
                preferredRefreshRate = mode.refreshRate
            }
            Log.i(TAG, "Asked for display mode ${mode.id}: ${mode.refreshRate} Hz, FPS limit ${display.maxFps ?: "none"}")
        }
        val pm = activity.getSystemService(PowerManager::class.java)
        if (requestSustained(display.sustainedPerformance, pm?.isSustainedPerformanceModeSupported == true, window::setSustainedPerformanceMode)) {
            Log.i(TAG, "Sustained performance mode on")
        }
    }

    /**
     * The mode at the current resolution to ask for, or null when the current one already is it. Without [maxFps] it
     * is the highest refresh rate. With one it is the lowest rate that is a whole multiple of the limit, so every frame
     * stays on screen equally long, else the highest.
     */
    fun refreshMode(modes: List<Mode>, current: Mode, maxFps: Int?): Mode? {
        val same = modes.filter { it.width == current.width && it.height == current.height }
        val fastest = same.maxByOrNull { it.refreshRate } ?: return null
        val even = maxFps?.takeIf { it > 0 }?.let { fps -> same.filter { multipleOf(it.refreshRate, fps) }.minByOrNull { it.refreshRate } }
        val pick = even ?: fastest
        return pick.takeIf { it.refreshRate != current.refreshRate }
    }

    private fun multipleOf(rate: Float, fps: Int): Boolean {
        val times = Math.round(rate / fps)
        return times >= 1 && kotlin.math.abs(rate - times * fps) <= 1f
    }

    /** Turns sustained performance mode on when auto-setup asked for it and the phone supports it. */
    fun requestSustained(requested: Boolean, supported: Boolean, set: (Boolean) -> Unit): Boolean {
        if (!requested || !supported) return false
        set(true)
        return true
    }
}
