package com.phonelauncher.engine

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.engine.game.ScaledSurfaceLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SurfaceScaleProbeActivity : Activity(), TextureView.SurfaceTextureListener {
    lateinit var surfaceLayer: ScaledSurfaceLayer
        private set

    @Volatile var scaledWidth = 0
        private set
    @Volatile var scaledHeight = 0
        private set
    @Volatile var lastEglWidth = 0
        private set
    @Volatile var lastEglHeight = 0
        private set
    @Volatile var frames = 0L
        private set
    @Volatile var presentedFrames = 0L
        private set
    @Volatile var stoppedCount = 0
        private set
    @Volatile var resumedCount = 0
        private set

    private var renderer: RenderThread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
        surfaceLayer = ScaledSurfaceLayer(this).apply {
            scale = 0.6f
            textureView.surfaceTextureListener = this@SurfaceScaleProbeActivity
            onWindowSizeChanged = { _, _, w, h ->
                scaledWidth = w
                scaledHeight = h
            }
        }
        setContentView(surfaceLayer)
    }

    override fun onStart() {
        super.onStart()
        surfaceLayer.scheduleResync()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        surfaceLayer.scheduleResync()
        resumedCount++
    }

    override fun onStop() {
        stoppedCount++
        surfaceLayer.markStale()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            surfaceLayer.scheduleResync()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideSystemBars()
        surfaceLayer.scheduleResync()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        surfaceLayer.markStale()
    }

    override fun onDestroy() {
        stopRenderer()
        super.onDestroy()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val (w, h) = surfaceLayer.applyReportedSize(surface, width, height) ?: return
        scaledWidth = w
        scaledHeight = h
        if (renderer == null) {
            renderer = RenderThread(Surface(surface)).also { it.start() }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val (w, h) = surfaceLayer.applyReportedSize(surface, width, height) ?: return
        scaledWidth = w
        scaledHeight = h
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = false

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        presentedFrames++
        surfaceLayer.onFramePresented()
    }

    fun stopRenderer() {
        renderer?.stopAndJoin()
        renderer = null
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private inner class RenderThread(private val windowSurface: Surface) : Thread("SurfaceScaleProbeGL") {
        @Volatile private var stopRequested = false
        private val done = CountDownLatch(1)

        fun stopAndJoin() {
            stopRequested = true
            done.await(3, TimeUnit.SECONDS)
        }

        override fun run() {
            var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
            try {
                dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                val vers = IntArray(2)
                check(EGL14.eglInitialize(dpy, vers, 0, vers, 1))
                val cfgAttrs = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE,
                )
                val cfgs = arrayOfNulls<EGLConfig>(1)
                val num = IntArray(1)
                check(EGL14.eglChooseConfig(dpy, cfgAttrs, 0, cfgs, 0, 1, num, 0) && num[0] > 0)
                ctx = EGL14.eglCreateContext(dpy, cfgs[0]!!, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
                check(ctx != EGL14.EGL_NO_CONTEXT)
                eglSurface = EGL14.eglCreateWindowSurface(dpy, cfgs[0]!!, windowSurface, intArrayOf(EGL14.EGL_NONE), 0)
                check(eglSurface != EGL14.EGL_NO_SURFACE)
                check(EGL14.eglMakeCurrent(dpy, eglSurface, eglSurface, ctx))

                val qW = IntArray(1)
                val qH = IntArray(1)
                while (!stopRequested) {
                    val drawW = scaledWidth.coerceAtLeast(2)
                    val drawH = scaledHeight.coerceAtLeast(2)
                    val surfW = lastEglWidth.coerceAtLeast(drawW)
                    val surfH = lastEglHeight.coerceAtLeast(drawH)

                    // Clear the full EGL surface to black, then draw green only inside the game's scaled viewport.
                    GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                    GLES20.glViewport(0, 0, surfW, surfH)
                    GLES20.glClearColor(0f, 0f, 0f, 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                    GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
                    GLES20.glScissor(0, 0, drawW, drawH)
                    GLES20.glViewport(0, 0, drawW, drawH)
                    GLES20.glClearColor(0f, 1f, 0f, 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                    EGL14.eglSwapBuffers(dpy, eglSurface)
                    if (EGL14.eglQuerySurface(dpy, eglSurface, EGL14.EGL_WIDTH, qW, 0) &&
                        EGL14.eglQuerySurface(dpy, eglSurface, EGL14.EGL_HEIGHT, qH, 0)
                    ) {
                        lastEglWidth = qW[0]
                        lastEglHeight = qH[0]
                    }
                    frames++
                    sleep(16)
                }
            } finally {
                if (dpy != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, eglSurface)
                    if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                    EGL14.eglTerminate(dpy)
                }
                windowSurface.release()
                done.countDown()
            }
        }
    }
}

@RunWith(AndroidJUnit4::class)
class SurfaceScaleResumeDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test
    fun scaledSurfaceSurvivesSleepWakeAndBackgroundReturn() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        val launchIntent = Intent(inst.targetContext, SurfaceScaleProbeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = inst.startActivitySync(launchIntent) as SurfaceScaleProbeActivity
        try {
            waitUntil("initial frames", 5_000) {
                activity.scaledWidth > 0 && activity.frames >= 10 && activity.presentedFrames >= 5
            }
            verifyFullGreenAndSize(activity, "initial")

            val stopsBeforeSleep = activity.stoppedCount
            val resumesBeforeSleep = activity.resumedCount
            shell("input keyevent KEYCODE_SLEEP")
            waitUntil("activity stopped on sleep", 5_000) { activity.stoppedCount > stopsBeforeSleep }
            Thread.sleep(1_000)

            val framesBeforeWake = activity.frames
            val presentedBeforeWake = activity.presentedFrames
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            waitUntil("resumed after wake", 5_000) {
                activity.resumedCount > resumesBeforeSleep &&
                    activity.frames >= framesBeforeWake + 10 &&
                    activity.presentedFrames >= presentedBeforeWake + 5
            }
            verifyFullGreenAndSize(activity, "after sleep/wake")

            val stopsBeforeHome = activity.stoppedCount
            val resumesBeforeHome = activity.resumedCount
            shell("input keyevent KEYCODE_HOME")
            waitUntil("activity stopped on home", 5_000) { activity.stoppedCount > stopsBeforeHome }
            Thread.sleep(1_000)

            val framesBeforeReturn = activity.frames
            val presentedBeforeReturn = activity.presentedFrames
            inst.targetContext.startActivity(launchIntent)
            waitUntil("resumed after home", 5_000) {
                activity.resumedCount > resumesBeforeHome &&
                    activity.frames >= framesBeforeReturn + 10 &&
                    activity.presentedFrames >= presentedBeforeReturn + 5
            }
            verifyFullGreenAndSize(activity, "after home/return")
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            activity.stopRenderer()
            inst.runOnMainSync { if (!activity.isFinishing) activity.finish() }
        }
    }

    private fun verifyFullGreenAndSize(activity: SurfaceScaleProbeActivity, phase: String) {
        waitUntil("$phase EGL size == scaled size", 3_000) {
            activity.lastEglWidth == activity.scaledWidth && activity.lastEglHeight == activity.scaledHeight
        }
        assertEquals("$phase eglWidth", activity.scaledWidth, activity.lastEglWidth)
        assertEquals("$phase eglHeight", activity.scaledHeight, activity.lastEglHeight)

        var colors = IntArray(0)
        var viewW = 0
        var viewH = 0
        waitUntil("$phase bitmap green everywhere", 3_000) {
            var matched = false
            inst.runOnMainSync {
                val tv = activity.surfaceLayer.textureView
                val bmp = tv.bitmap ?: return@runOnMainSync
                viewW = bmp.width
                viewH = bmp.height
                val bl = bmp.getPixel((bmp.width * 0.15f).toInt(), (bmp.height * 0.85f).toInt())
                val center = bmp.getPixel(bmp.width / 2, bmp.height / 2)
                val tr = bmp.getPixel((bmp.width * 0.85f).toInt(), (bmp.height * 0.15f).toInt())
                colors = intArrayOf(bl, center, tr)
                bmp.recycle()
                matched = isGreen(bl) && isGreen(center) && isGreen(tr)
            }
            matched
        }
        Log.i(
            TAG,
            "$phase ok: view=${viewW}x$viewH scaled=${activity.scaledWidth}x${activity.scaledHeight} " +
                "egl=${activity.lastEglWidth}x${activity.lastEglHeight} stopped=${activity.stoppedCount} " +
                "samples=${colors.map { "#%08X".format(it) }}",
        )
        assertTrue("$phase bottom-left not green", isGreen(colors[0]))
        assertTrue("$phase center not green", isGreen(colors[1]))
        assertTrue("$phase top-right not green (shrunk corner bug!)", isGreen(colors[2]))
    }

    private fun isGreen(px: Int): Boolean = Color.green(px) >= 200 && Color.red(px) <= 40 && Color.blue(px) <= 40

    private fun waitUntil(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        assertTrue("Timed out waiting for $label", condition())
    }

    private fun shell(cmd: String) {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    private companion object {
        const val TAG = "SurfaceScaleProbe"
    }
}
