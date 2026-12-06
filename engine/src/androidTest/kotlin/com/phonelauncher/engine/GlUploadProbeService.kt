package com.phonelauncher.engine

import android.app.Service
import android.content.Intent
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.os.Binder
import android.os.IBinder
import android.system.Os
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.concurrent.thread

/**
 * A plain GLES 3 client, without the game, its renderers or the engine's hooks, that makes the texture uploads
 * 26.2 makes: six 1024x1024 cube-map faces from a pixel unpack buffer with GL_UNPACK_IMAGE_HEIGHT set to 6144,
 * then a 512x64 glTexSubImage2D from client memory every frame. Runs in its own process because the emulator
 * can hang or abort it; it writes "frames bytesWritten" to [EXTRA_OUT] every 10 frames.
 */
class GlUploadProbeService : Service() {
    override fun onBind(intent: Intent): IBinder {
        val out = File(intent.getStringExtra(EXTRA_OUT)!!)
        val keepImageHeight = intent.getBooleanExtra(EXTRA_KEEP_IMAGE_HEIGHT, false)
        thread(name = "GlUploadProbe") { run(out, keepImageHeight) }
        return Binder()
    }

    private fun run(out: File, keepImageHeight: Boolean) {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(dpy, IntArray(1), 0, IntArray(1), 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
        )
        EGL14.eglChooseConfig(dpy, attrs, 0, configs, 0, 1, IntArray(1), 0)
        val ctx = EGL14.eglCreateContext(dpy, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(dpy, configs[0], intArrayOf(EGL14.EGL_WIDTH, 64, EGL14.EGL_HEIGHT, 64, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(dpy, surface, surface, ctx)) { "eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}" }

        val ids = IntArray(3)
        GLES30.glGenTextures(2, ids, 0)
        GLES30.glGenBuffers(1, ids, 2)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, ids[2])
        GLES30.glBufferData(GLES30.GL_PIXEL_UNPACK_BUFFER, FACE_BYTES, null, GLES30.GL_STREAM_DRAW)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, ids[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 1024)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_IMAGE_HEIGHT, 6144)
        // With the unpack buffer bound, null pixels are offset 0 into it.
        for (face in 0 until 6) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face, 0, GLES30.GL_RGBA8, 1024, 1024, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
        if (!keepImageHeight) GLES30.glPixelStorei(GLES30.GL_UNPACK_IMAGE_HEIGHT, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[1])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 512, 64, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 512)
        val pixels = endOfMapping(File(cacheDir, "probe-pixels"), ATLAS_BYTES)
        val io = File("/proc/self/task/${Os.gettid()}/io")
        val scratch = IntArray(1)
        var frames = 0
        while (true) {
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 512, 64, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            // A call with a reply, as the game makes next. Without one the emulator reads the following commands
            // as the rest of the oversized upload and its host side crashed.
            GLES30.glGenTextures(1, scratch, 0)
            GLES30.glDeleteTextures(1, scratch, 0)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(dpy, surface)
            if (++frames % 10 == 0) {
                val written = io.readLines().first { it.startsWith("wchar:") }.substringAfter(':').trim()
                out.writeText("$frames $written")
            }
        }
    }

    /**
     * [size] bytes of a file mapping whose next page lies past the end of the file, like a game buffer at the end
     * of its allocation: reading past it faults instead of reading neighbouring memory.
     */
    private fun endOfMapping(file: File, size: Int): ByteBuffer = RandomAccessFile(file, "rw").use { raf ->
        val page = Os.sysconf(android.system.OsConstants._SC_PAGESIZE).toInt()
        val map = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, (size + page).toLong())
        raf.setLength(size.toLong())
        map.limit(size)
        map
    }

    companion object {
        const val EXTRA_OUT = "out"
        const val EXTRA_KEEP_IMAGE_HEIGHT = "keepImageHeight"
        private const val EGL_OPENGL_ES3_BIT = 0x40
        private const val FACE_BYTES = 1024 * 1024 * 4
        private const val ATLAS_BYTES = 512 * 64 * 4
    }
}
