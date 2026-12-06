package com.phonelauncher.device

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

data class GlesStrings(val vendor: String, val renderer: String, val version: String, val extensions: String)

/** What EGL returned while tearing the probe context down. */
data class GlesTeardown(val released: Boolean, val surfaceDestroyed: Boolean?, val contextDestroyed: Boolean?)

/** Reads GPU strings from a throwaway 1x1 pbuffer GLES context on its own thread. */
internal object GlesProbe {
    private const val EGL_OPENGL_ES3_BIT_KHR = 0x40

    suspend fun read(onTeardown: (GlesTeardown) -> Unit = {}): GlesStrings? =
        Executors.newSingleThreadExecutor { Thread(it, "gles-probe") }.asCoroutineDispatcher().use { thread ->
            withContext(thread) { runCatching { readOnThisThread(onTeardown) }.getOrNull() }
        }

    private fun readOnThisThread(onTeardown: (GlesTeardown) -> Unit): GlesStrings? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        try {
            val (config, clientVersion) = chooseConfig(display, EGL_OPENGL_ES3_BIT_KHR)?.let { it to 3 }
                ?: chooseConfig(display, EGL14.EGL_OPENGL_ES2_BIT)?.let { it to 2 }
                ?: return null
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, clientVersion, EGL14.EGL_NONE), 0,
            )
            if (context == EGL14.EGL_NO_CONTEXT) return null
            surface = EGL14.eglCreatePbufferSurface(
                display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
            return GlesStrings(
                vendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty(),
                renderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty(),
                version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty(),
                extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty(),
            )
        } finally {
            val released = EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            val surfaceDestroyed = if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface) else null
            val contextDestroyed = if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context) else null
            EGL14.eglReleaseThread()
            onTeardown(GlesTeardown(released, surfaceDestroyed, contextDestroyed))
            // No eglTerminate: the default display is shared with the UI's renderer in this process.
        }
    }

    private fun chooseConfig(display: EGLDisplay, renderableType: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, renderableType,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] < 1) return null
        return configs[0]
    }
}
