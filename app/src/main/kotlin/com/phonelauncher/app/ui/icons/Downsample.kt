package com.phonelauncher.app.ui.icons

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/** Decodes images with their short side at most a given size, scaled while decoding so no full-size copy is made. */
object Downsample {
    fun file(file: File, maxPx: Int): Bitmap? = decode(maxPx) { BitmapFactory.decodeFile(file.path, it) }

    fun bytes(bytes: ByteArray, maxPx: Int): Bitmap? = decode(maxPx) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }

    /** Halves by sampling while that stays at or above [maxPx], then lets the decoder scale the rest of the way. */
    fun options(width: Int, height: Int, maxPx: Int): BitmapFactory.Options {
        val short = minOf(width, height)
        var sample = 1
        while (short / (sample * 2) >= maxPx) sample *= 2
        val sampled = short / sample
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            if (maxPx in 1 until sampled) {
                inScaled = true
                inDensity = sampled
                inTargetDensity = maxPx
            }
        }
    }

    private inline fun decode(maxPx: Int, read: (BitmapFactory.Options) -> Bitmap?): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else read(options(bounds.outWidth, bounds.outHeight, maxPx))
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
