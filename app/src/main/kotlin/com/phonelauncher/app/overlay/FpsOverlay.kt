package com.phonelauncher.app.overlay

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.phonelauncher.core.model.LiveFrameStats
import com.phonelauncher.core.model.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The FPS overlay inside the game Activity. Remove it with [remove]; it also stops when its view leaves the window. */
class FpsOverlay private constructor(val view: FpsOverlayView, private val parent: FrameLayout) {
    fun remove() {
        parent.removeView(view)
    }

    companion object {
        /**
         * Adds the overlay below [com.phonelauncher.engine.controls.GameControls] (above the game surface at index 1),
         * shown while [showFps] is true and drawn from [live]. Call on the main thread.
         */
        fun attach(controlLayout: FrameLayout, live: Flow<LiveFrameStats>, showFps: Flow<Boolean>): FpsOverlay {
            val view = FpsOverlayView(controlLayout.context)
            view.visibility = View.GONE
            val margin = (12 * controlLayout.resources.displayMetrics.density).roundToInt()
            val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
            lp.setMargins(margin, margin, margin, margin)
            view.addOnAttachStateChangeListener(Binder(view, live, showFps))
            controlLayout.addView(view, 1.coerceAtMost(controlLayout.childCount), lp)
            return FpsOverlay(view, controlLayout)
        }

        fun attach(controlLayout: FrameLayout, live: Flow<LiveFrameStats>, settings: SettingsRepository): FpsOverlay =
            attach(controlLayout, live, settings.settings.map { it.fpsOverlay })
    }

    private class Binder(
        private val view: FpsOverlayView,
        private val live: Flow<LiveFrameStats>,
        private val showFps: Flow<Boolean>,
    ) : View.OnAttachStateChangeListener {
        private var scope: CoroutineScope? = null

        override fun onViewAttachedToWindow(v: View) {
            val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            scope = s
            s.launch {
                showFps.distinctUntilChanged().collectLatest { on ->
                    view.visibility = if (on) View.VISIBLE else View.GONE
                    if (on) live.collect(view::show)
                }
            }
        }

        override fun onViewDetachedFromWindow(v: View) {
            scope?.cancel()
            scope = null
        }
    }
}
