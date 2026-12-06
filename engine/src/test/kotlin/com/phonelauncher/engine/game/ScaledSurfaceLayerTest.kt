package com.phonelauncher.engine.game

import android.app.Activity
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.View.MeasureSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w2000dp-h921dp-land-mdpi")
class ScaledSurfaceLayerTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    }.setup().get()

    private class RecordingSurfaceTexture : SurfaceTexture(0) {
        var bufferW = 0
            private set
        var bufferH = 0
            private set
        val calls = mutableListOf<Pair<Int, Int>>()

        override fun setDefaultBufferSize(width: Int, height: Int) {
            super.setDefaultBufferSize(width, height)
            bufferW = width
            bufferH = height
            calls += width to height
        }
    }

    private fun laidOutLayer(st: RecordingSurfaceTexture, width: Int, height: Int, scale: Float): ScaledSurfaceLayer =
        ScaledSurfaceLayer(activity).apply {
            this.scale = scale
            textureView.setSurfaceTexture(st)
            activity.setContentView(this)
            measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            layout(0, 0, width, height)
        }

    @Test
    fun friendlyRoundsDownToEvenAndClampsMinimum() {
        assertEquals(1200, GameActivity.friendly(2000, 0.6f))
        assertEquals(552, GameActivity.friendly(921, 0.6f))
        assertEquals(2, GameActivity.friendly(1, 0.25f))
    }

    @Test
    fun restoresScaledBufferSizeAfterSystemResetWithoutDuplicateGameResize() {
        val st = RecordingSurfaceTexture()
        val layer = laidOutLayer(st, 2000, 921, 0.6f)
        val notifications = mutableListOf<List<Int>>()
        layer.onWindowSizeChanged = { pw, ph, w, h -> notifications += listOf(pw, ph, w, h) }

        val applied = layer.applyReportedSize(st, 2000, 921)
        assertEquals(1200 to 552, applied)
        assertEquals(1200, st.bufferW)
        assertEquals(552, st.bufferH)

        // Mimic Android resetting SurfaceTexture's default buffer size back to full view size on unlock.
        st.setDefaultBufferSize(2000, 921)
        layer.markStale()
        layer.onFramePresented()
        assertEquals(1200, st.bufferW)
        assertEquals(552, st.bufferH)
        assertTrue(notifications.isEmpty())

        st.setDefaultBufferSize(2000, 921)
        layer.scheduleResync()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1200, st.bufferW)
        assertEquals(552, st.bufferH)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun emitsWindowResizeOnceWhenResolutionScaleChanges() {
        val st = RecordingSurfaceTexture()
        val layer = laidOutLayer(st, 2000, 921, 0.6f)
        val notifications = mutableListOf<List<Int>>()
        layer.onWindowSizeChanged = { pw, ph, w, h -> notifications += listOf(pw, ph, w, h) }
        layer.applyReportedSize(st, 2000, 921)

        layer.scale = 0.8f
        layer.syncBufferSize(notifyGameIfChanged = true)

        assertEquals(1600, st.bufferW)
        assertEquals(736, st.bufferH)
        assertEquals(listOf(listOf(2000, 921, 1600, 736)), notifications)
    }
}
