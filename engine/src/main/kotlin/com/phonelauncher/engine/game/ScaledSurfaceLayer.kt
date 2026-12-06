package com.phonelauncher.engine.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.SurfaceTexture
import android.view.Choreographer
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout

/**
 * Hosts the game's TextureView and keeps its buffer scaled after Android rebuilds the texture layer
 * on screen unlock or visibility return.
 */
class ScaledSurfaceLayer(context: Context) : FrameLayout(context) {
    private val innerView = ScaledTextureView(context)
    val textureView: TextureView get() = innerView

    var scale: Float = 1f
    var onWindowSizeChanged: ((physicalW: Int, physicalH: Int, scaledW: Int, scaledH: Int) -> Unit)? = null

    private var lastPhysicalW = 0
    private var lastPhysicalH = 0
    private var lastScaledW = 0
    private var lastScaledH = 0
    private var resyncFramesRemaining = 0
    private var frameCallbackPosted = false

    private val postDrawSync = Runnable { syncBufferSize(notifyGameIfChanged = true) }
    private val frameCallback = Choreographer.FrameCallback {
        frameCallbackPosted = false
        post(postDrawSync)
    }

    init {
        addView(innerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val drawn = super.drawChild(canvas, child, drawingTime)
        // Android resets SurfaceTexture's default buffer size inside TextureView.draw(); restore the scaled size before RenderThread syncs.
        if (child === innerView) syncBufferSize(notifyGameIfChanged = true)
        return drawn
    }

    override fun onDetachedFromWindow() {
        cancelScheduledSync()
        super.onDetachedFromWindow()
    }

    /** Marks the layer for post-frame buffer resync after leaving the screen or trimming graphics memory. */
    fun markStale() {
        resyncFramesRemaining = RESYNC_FRAMES
    }

    /** Re-applies the scaled buffer size now and after the next frame traversal completes. */
    fun scheduleResync() {
        resyncFramesRemaining = RESYNC_FRAMES
        syncBufferSize(notifyGameIfChanged = true)
        if (!frameCallbackPosted && isAttachedToWindow) {
            frameCallbackPosted = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    /** Re-asserts the scaled buffer size across the first frames rendered after resume. */
    fun onFramePresented() {
        if (resyncFramesRemaining > 0) {
            resyncFramesRemaining--
            syncBufferSize(notifyGameIfChanged = true)
        }
    }

    /** Applies the scaled buffer size for an explicit SurfaceTexture callback report and records the size. */
    fun applyReportedSize(surface: SurfaceTexture, physicalW: Int, physicalH: Int): Pair<Int, Int>? {
        if (physicalW <= 0 || physicalH <= 0) return null
        val w = GameActivity.friendly(physicalW, scale)
        val h = GameActivity.friendly(physicalH, scale)
        surface.setDefaultBufferSize(w, h)
        lastPhysicalW = physicalW
        lastPhysicalH = physicalH
        lastScaledW = w
        lastScaledH = h
        return w to h
    }

    /** Restores the scaled buffer size on the active SurfaceTexture and notifies the game only when dimensions change. */
    fun syncBufferSize(notifyGameIfChanged: Boolean) {
        val surface = innerView.surfaceTexture ?: return
        val pw = innerView.width
        val ph = innerView.height
        if (pw <= 0 || ph <= 0) return
        val w = GameActivity.friendly(pw, scale)
        val h = GameActivity.friendly(ph, scale)
        surface.setDefaultBufferSize(w, h)
        if (pw != lastPhysicalW || ph != lastPhysicalH || w != lastScaledW || h != lastScaledH) {
            lastPhysicalW = pw
            lastPhysicalH = ph
            lastScaledW = w
            lastScaledH = h
            if (notifyGameIfChanged) onWindowSizeChanged?.invoke(pw, ph, w, h)
        }
    }

    private fun cancelScheduledSync() {
        if (frameCallbackPosted) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameCallbackPosted = false
        }
        removeCallbacks(postDrawSync)
    }

    private inner class ScaledTextureView(context: Context) : TextureView(context) {
        init {
            isOpaque = true
        }

        override fun buildLayer() {
            super.buildLayer()
            syncBufferSize(notifyGameIfChanged = true)
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == VISIBLE) scheduleResync() else markStale()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility == VISIBLE) scheduleResync() else markStale()
        }
    }

    private companion object {
        const val RESYNC_FRAMES = 6
    }
}
