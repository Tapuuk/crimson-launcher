package com.phonelauncher.app

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.OverlayTestActivity
import com.phonelauncher.app.overlay.FpsOverlayView
import com.phonelauncher.core.model.LiveFrameStats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class FpsOverlayTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun launch(theme: String? = null, showFps: Boolean = true): ActivityScenario<OverlayTestActivity> {
        val intent = Intent(instrumentation.targetContext, OverlayTestActivity::class.java)
            .putExtra("showFps", showFps)
            .putExtra("hitchEveryMs", 3_000L)
            .putExtra("hitchMs", 200L)
        if (theme != null) intent.putExtra("theme", theme)
        return ActivityScenario.launch(intent)
    }

    private fun <T> ActivityScenario<OverlayTestActivity>.get(block: (OverlayTestActivity) -> T): T {
        val out = AtomicReference<T>()
        onActivity { out.set(block(it)) }
        return out.get()
    }

    private fun waitFor(timeoutMs: Long, what: String, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!check()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(50)
        }
    }

    @Test
    fun showsLiveFpsFromTheRecorderAndFollowsTheSetting() {
        launch().use { sc ->
            sc.awaitLive()
            val live = sc.get { it.session!!.live.value }
            Log.i("FpsOverlayTest", "live fps ${live.fps}, frames ${live.recentFrameMs.size}")
            waitFor(10_000, "overlay visible") { sc.get { it.overlay?.view?.visibility } == View.VISIBLE }
            val view = sc.get { it.overlay!!.view }
            assertFalse(view.isClickable)
            assertFalse(view.isFocusable)
            assertTrue(view.width > 0)

            val settings = sc.get { it.settings }
            runBlocking { settings.update { it.copy(fpsOverlay = false) } }
            waitFor(10_000, "overlay hidden") { sc.get { it.overlay!!.view.visibility } == View.GONE }
            runBlocking { settings.update { it.copy(fpsOverlay = true) } }
            waitFor(10_000, "overlay shown again") { sc.get { it.overlay!!.view.visibility } == View.VISIBLE }
        }
    }

    /**
     * Setup waits, not performance checks: app startup and other agents' test processes on the shared
     * emulators can delay the session's start by several seconds.
     */
    private fun ActivityScenario<OverlayTestActivity>.awaitLive() {
        // A covered activity loses its surface, and the synthetic game stops producing frames.
        bringToFront()
        waitFor(20_000, "live stats") { get { it.session?.live?.value?.let { s -> s.fps > 20f && s.recentFrameMs.size == LiveFrameStats.WINDOW } } == true }
    }

    private fun ActivityScenario<OverlayTestActivity>.focused(): Boolean = get { it.hasWindowFocus() }

    /**
     * Other agents' apps can open on top of the test activity on the shared emulators. Focus can also
     * stay away for a while on a loaded system without anything covering the window, which still draws,
     * so this does not fail; the touch test checks what actually arrived.
     */
    private fun ActivityScenario<OverlayTestActivity>.bringToFront() {
        if (focused()) return
        PageSizeNotice.dismiss()
        if (focused()) return
        val taskId = get { it.taskId }
        Log.i("FpsOverlayTest", "test activity lost focus, moving its task to the front")
        instrumentation.targetContext.getSystemService(ActivityManager::class.java).moveTaskToFront(taskId, 0)
        val end = SystemClock.uptimeMillis() + 10_000
        while (!focused() && SystemClock.uptimeMillis() < end) Thread.sleep(50)
        if (!focused()) Log.w("FpsOverlayTest", "test activity still without focus after moving it to the front")
    }

    private fun ActivityScenario<OverlayTestActivity>.awaitOverlay() {
        bringToFront()
        waitFor(20_000, "overlay") { get { it.overlay?.view?.let { v -> v.isShown && v.width > 0 } } == true }
    }

    @Test
    fun touchesReachTheSurfaceUnderneath() {
        launch().use { sc ->
            sc.awaitOverlay()
            var attempt = 0
            while (true) {
                attempt++
                sc.bringToFront()
                val loc = IntArray(2)
                val view = sc.get { it.overlay!!.view.also { v -> v.getLocationOnScreen(loc) } }
                val x = loc[0] + view.width / 2f
                val y = loc[1] + view.height / 2f
                val before = sc.get { it.surfaceTouches.get() }
                val sent = runCatching {
                    repeat(3) {
                        val t = SystemClock.uptimeMillis()
                        instrumentation.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
                        instrumentation.sendPointerSync(MotionEvent.obtain(t, t + 30, MotionEvent.ACTION_UP, x, y, 0))
                    }
                }
                val touches = sc.get { it.surfaceTouches.get() } - before
                // Injecting into another app's window throws; a window on top swallows the touches.
                if ((sent.isFailure || touches != 3) && attempt < 3) {
                    Log.i("FpsOverlayTest", "attempt $attempt: $touches touches arrived, focused ${sc.focused()}, ${sent.exceptionOrNull()}; retrying")
                    continue
                }
                sent.getOrThrow()
                assertEquals("touches through the overlay (focused ${sc.focused()})", 3, touches)
                break
            }
        }
    }

    @Test
    fun drawingIsCheapAndAllocatesNothing() {
        launch().use { sc ->
            sc.awaitOverlay()
            sc.awaitLive()

            val metrics = ArrayList<Long>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                sc.bringToFront()
                val handler = Handler(Looper.getMainLooper())
                val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
                    synchronized(metrics) { metrics += m.getMetric(FrameMetrics.DRAW_DURATION) }
                }
                val view = sc.get { it.overlay!!.view }
                val driving = AtomicBoolean(true)
                // The overlay only redraws when live stats change, which can leave the window idle for seconds.
                val redraw = object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        if (!driving.get()) return
                        view.invalidate()
                        Choreographer.getInstance().postFrameCallback(this)
                    }
                }
                sc.onActivity {
                    it.window.addOnFrameMetricsAvailableListener(listener, handler)
                    Choreographer.getInstance().postFrameCallback(redraw)
                }
                Thread.sleep(3_000)
                driving.set(false)
                sc.onActivity {
                    // API 26 throws an NPE here once the window has reset its observer list.
                    runCatching { it.window.removeOnFrameMetricsAvailableListener(listener) }
                }
                synchronized(metrics) {
                    assertTrue("no window frames", metrics.isNotEmpty())
                    Log.i("FpsOverlayTest", "window frames ${metrics.size}, DRAW_DURATION avg ${metrics.average() / 1000} us, max ${metrics.max() / 1000} us")
                }
            }

            val stats = LiveFrameStats(58.6f, FloatArray(LiveFrameStats.WINDOW) { if (it % 17 == 0) 45f else 16.7f })
            val result = sc.get { a ->
                val view: FpsOverlayView = a.overlay!!.view
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                repeat(200) { view.show(stats); view.draw(canvas) }
                @Suppress("DEPRECATION")
                Debug.startAllocCounting()
                @Suppress("DEPRECATION")
                val allocBefore = Debug.getThreadAllocCount()
                val t = System.nanoTime()
                repeat(1_000) {
                    view.show(stats)
                    view.draw(canvas)
                }
                val drawNs = (System.nanoTime() - t) / 1_000
                @Suppress("DEPRECATION")
                val allocs = Debug.getThreadAllocCount() - allocBefore
                @Suppress("DEPRECATION")
                val probeBefore = Debug.getThreadAllocCount()
                repeat(10) { ByteArray(16 + it) }
                @Suppress("DEPRECATION")
                val probe = Debug.getThreadAllocCount() - probeBefore
                @Suppress("DEPRECATION")
                Debug.stopAllocCounting()
                Triple(drawNs, allocs, probe)
            }
            Log.i("FpsOverlayTest", "show+draw (software canvas): ${result.first / 1000.0} us each; allocations in 1000 runs: ${result.second}; counter check: ${result.third}")
            assertTrue("draw too slow: ${result.first} ns", result.first < 2_000_000)
            if (result.third >= 10) assertEquals(0, result.second)
        }
    }

    @Test
    fun screenshots() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        for (theme in listOf("light", "dark")) {
            launch(theme).use { sc ->
                sc.awaitOverlay()
                sc.awaitLive()
                waitFor(20_000, "a hitch in the middle of the graph") {
                    sc.get { a -> a.session!!.live.value.recentFrameMs.withIndex().any { (i, ms) -> ms > 100f && i in 40..80 } }
                }
                sc.bringToFront()
                Thread.sleep(300)
                Shots.save("overlay-$theme", instrumentation.uiAutomation.takeScreenshot())
            }
        }
    }
}
