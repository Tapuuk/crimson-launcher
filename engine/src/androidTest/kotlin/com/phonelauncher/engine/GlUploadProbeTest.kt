package com.phonelauncher.engine

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The texture uploads behind the emulator stall, made by a plain GLES 3 client with no game,
 * renderer or engine hook in its process.
 */
@RunWith(AndroidJUnit4::class)
class GlUploadProbeTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().context

    enum class Outcome { RUNNING, STALLED, DIED, NEVER_STARTED }

    @Test fun uploadsAtTheGameSizesKeepRunning() {
        assertEquals(Outcome.RUNNING, probe(keepImageHeight = false))
    }

    /**
     * GL_UNPACK_IMAGE_HEIGHT only applies to 3D and array uploads, so a 2D upload must not depend on it. The
     * emulator's guest encoder sizes the 2D upload with it anyway, reads past the client's buffer and hangs
     * (or, on Android 8, aborts).
     */
    @Test fun uploadsAfterImageHeightIsLeftSetKeepRunning() {
        val outcome = probe(keepImageHeight = true)
        assumeFalse(EMULATOR_ENCODER, isEmulator() && outcome in setOf(Outcome.STALLED, Outcome.DIED))
        assertEquals(Outcome.RUNNING, outcome)
    }

    private fun probe(keepImageHeight: Boolean): Outcome {
        probePid()?.let(Process::killProcess)
        val out = File(ctx.cacheDir, "probe-$keepImageHeight.txt").apply { delete() }
        val intent = Intent(ctx, GlUploadProbeService::class.java)
            .putExtra(GlUploadProbeService.EXTRA_OUT, out.absolutePath)
            .putExtra(GlUploadProbeService.EXTRA_KEEP_IMAGE_HEIGHT, keepImageHeight)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        check(ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            fun read() = out.takeIf { it.isFile }?.readText()?.split(' ')?.mapNotNull(String::toLongOrNull)?.takeIf { it.size == 2 }
            var pid: Int? = null
            val started = System.currentTimeMillis() + 10_000
            while (pid == null && System.currentTimeMillis() < started) {
                Thread.sleep(100)
                pid = probePid()
            }
            if (pid == null) return Outcome.NEVER_STARTED.also { log(keepImageHeight, it, null, null) }
            var first: List<Long>? = null
            val deadline = System.currentTimeMillis() + 20_000
            while (first == null && System.currentTimeMillis() < deadline && probePid() == pid) {
                Thread.sleep(250)
                first = read()
            }
            if (first == null) {
                val outcome = if (probePid() != pid) Outcome.DIED else Outcome.STALLED
                log(keepImageHeight, outcome, null, null)
                if (outcome == Outcome.STALLED) logProbeThreadIo(pid)
                return outcome
            }
            Thread.sleep(SAMPLE_MS)
            val second = read()!!
            val outcome = when {
                probePid() != pid -> Outcome.DIED
                second[0] > first[0] -> Outcome.RUNNING
                else -> Outcome.STALLED
            }
            log(keepImageHeight, outcome, first, second)
            return outcome
        } finally {
            ctx.unbindService(connection)
            probePid()?.let(Process::killProcess)
            Thread.sleep(500)
        }
    }

    private fun log(keepImageHeight: Boolean, outcome: Outcome, first: List<Long>?, second: List<Long>?) {
        val perFrame = if (first != null && second != null && second[0] > first[0]) (second[1] - first[1]) / (second[0] - first[0]) else null
        Log.i(TAG, "keepImageHeight=$keepImageHeight: $outcome, frames ${first?.get(0)} -> ${second?.get(0)} over ${SAMPLE_MS / 1000} s, ${perFrame ?: "?"} bytes written per frame")
    }

    /** What the stalled upload thread does for 2 s: its read and write calls and the bytes they moved. */
    private fun logProbeThreadIo(pid: Int) {
        val task = File("/proc/$pid/task").listFiles().orEmpty()
            .firstOrNull { runCatching { File(it, "comm").readText().trim() }.getOrNull() == "GlUploadProbe" } ?: return
        fun io() = File(task, "io").readLines().associate { it.substringBefore(':') to it.substringAfter(':').trim().toLong() }
        val before = io()
        Thread.sleep(2_000)
        Log.i(TAG, "stalled upload thread over 2 s: ${io().mapValues { (k, v) -> v - (before[k] ?: v) }}")
    }

    private fun probePid(): Int? = ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
        .firstOrNull { it.processName == ctx.packageName + ":glprobe" }?.pid

    private fun isEmulator() = File("/dev/goldfish_pipe").exists() || File("/dev/goldfish_pipe_dprctd").exists() ||
        android.os.Build.HARDWARE in setOf("ranchu", "goldfish")

    companion object {
        private const val TAG = "GlUploadProbeTest"
        private const val SAMPLE_MS = 10_000L
        const val EMULATOR_ENCODER =
            "the emulator's GLES encoder sizes a 2D upload with GL_UNPACK_IMAGE_HEIGHT and reads past the client's buffer"
    }
}
