package com.phonelauncher.app.debug

import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.SurfaceHolder
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** A frame ring the render thread fills and the recorder drains, like the engine's native hook. */
class SyntheticFrames : FrameTimeSource {
    override val capacity = FrameTimeSource.RING_CAPACITY
    private val ring = LongArray(capacity)
    private var head = 0
    private var size = 0
    private var dropped = 0L

    @Synchronized
    fun push(t: Long) {
        if (size == capacity) {
            dropped++
            size--
        }
        ring[(head + size) % capacity] = t
        size++
    }

    @Synchronized
    override fun drain(out: LongArray): Int {
        val n = minOf(out.size, size)
        for (i in 0 until n) out[i] = ring[(head + i) % capacity]
        head = (head + n) % capacity
        size -= n
        return n
    }

    @Synchronized
    override fun droppedCount(): Long = dropped
}

class SyntheticHandle(override val frames: FrameTimeSource, override val gameDir: File) : GameHandle {
    override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
    override suspend fun awaitExit() = ExitInfo(0, null, ExitReason.USER_STOPPED, System.currentTimeMillis())
    override fun stop() = Unit
}

/**
 * Draws a moving square into a SurfaceView on its own thread every vsync and records each present,
 * with a software canvas: tearing down a lockHardwareCanvas surface crashes the emulator's EGL.
 * with a [hitchMs] stall every [hitchEveryMs] so the overlay has something to show.
 */
class SurfaceRenderer(
    private val holder: SurfaceHolder,
    private val frames: SyntheticFrames,
    private val hitchEveryMs: Long,
    private val hitchMs: Long,
) : Choreographer.FrameCallback {
    private val thread = HandlerThread("synthetic-game").apply { start() }
    private val handler = Handler(thread.looper)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var choreographer: Choreographer? = null
    private var startNs = 0L
    private var nextHitchNs = 0L
    @Volatile private var running = true

    fun start() = handler.post {
        choreographer = Choreographer.getInstance()
        startNs = System.nanoTime()
        nextHitchNs = startNs + hitchEveryMs * 1_000_000
        choreographer?.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val now = System.nanoTime()
        if (hitchEveryMs > 0 && now >= nextHitchNs) {
            Thread.sleep(hitchMs)
            nextHitchNs = now + hitchEveryMs * 1_000_000
        }
        val canvas = runCatching { holder.lockCanvas() }.getOrNull()
        if (canvas != null) {
            val w = canvas.width.toFloat()
            val h = canvas.height.toFloat()
            val phase = ((now - startNs) % 4_000_000_000L) / 4e9f
            canvas.drawColor(Color.rgb(34, 92, 160))
            paint.color = Color.rgb(96, 168, 72)
            canvas.drawRect(0f, h * 0.7f, w, h, paint)
            paint.color = Color.WHITE
            val size = h * 0.2f
            val x = phase * (w - size)
            canvas.drawRect(x, h * 0.5f - size, x + size, h * 0.5f, paint)
            holder.unlockCanvasAndPost(canvas)
            frames.push(System.nanoTime())
        }
        choreographer?.postFrameCallback(this)
    }

    /** Returns once the render thread has finished its current frame, so the surface can go away. */
    fun stop() {
        if (!running) return
        running = false
        val done = java.util.concurrent.CountDownLatch(1)
        if (handler.post {
                choreographer?.removeFrameCallback(this)
                done.countDown()
            }
        ) done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        thread.quitSafely()
    }
}
