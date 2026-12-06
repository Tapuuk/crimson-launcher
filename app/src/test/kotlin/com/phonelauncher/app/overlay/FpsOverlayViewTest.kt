package com.phonelauncher.app.overlay

import android.app.Application
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.core.model.LiveFrameStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FpsOverlayViewTest {
    private val view = FpsOverlayView(ApplicationProvider.getApplicationContext())
    private val frames = FloatArray(10) { 16.7f }

    private fun measuredHeight(): Int {
        view.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        return view.measuredHeight
    }

    @Test
    fun theMemoryLineShowsUsedAndMaxHeapInMegabytes() {
        view.show(LiveFrameStats(60f, frames))
        val without = measuredHeight()
        assertTrue(view.toString(), view.toString().endsWith("fps=60 memory="))

        view.show(LiveFrameStats(60f, frames, heapUsedBytes = 312L * MB + 5, heapMaxBytes = 1434L * MB))
        assertTrue(view.toString(), view.toString().endsWith("fps=60 memory=Memory 312 / 1434 MB"))
        assertTrue("the memory line adds height", measuredHeight() > without)

        view.show(LiveFrameStats(60f, frames, heapUsedBytes = 0, heapMaxBytes = 2048L * MB))
        assertTrue(view.toString(), view.toString().endsWith("memory=Memory 0 / 2048 MB"))
    }

    @Test
    fun theMemoryLineGoesAwayWithoutAReading() {
        view.show(LiveFrameStats(60f, frames))
        val without = measuredHeight()
        view.show(LiveFrameStats(45f, frames, heapUsedBytes = 100L * MB, heapMaxBytes = 1000L * MB))
        view.show(LiveFrameStats(45f, frames, heapUsedBytes = -1, heapMaxBytes = -1))
        assertTrue(view.toString(), view.toString().endsWith("fps=45 memory="))
        assertEquals(without, measuredHeight())
    }

    @Test
    fun nonFiniteFpsIsGuardedToZero() {
        view.show(LiveFrameStats(Float.NaN, frames))
        assertTrue(view.toString(), view.toString().contains("fps=0 "))
        view.show(LiveFrameStats(Float.POSITIVE_INFINITY, frames))
        assertTrue(view.toString(), view.toString().contains("fps=0 "))
    }

    @Test
    fun longMemoryStringExpandsWidthToFit() {
        view.show(LiveFrameStats(60f, frames, heapUsedBytes = 12345L * MB, heapMaxBytes = 65536L * MB))
        view.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        assertTrue(view.toString(), view.toString().endsWith("memory=Memory 12345 / 65536 MB"))
        assertTrue("measuredWidth=${view.measuredWidth}", view.measuredWidth >= (FpsOverlayView.WIDTH_DP * view.resources.displayMetrics.density).toInt())
    }

    private companion object {
        const val MB = 1024L * 1024
    }
}
