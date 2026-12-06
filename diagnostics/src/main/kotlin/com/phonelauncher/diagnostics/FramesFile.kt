package com.phonelauncher.diagnostics

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Appends frame present timestamps to frames.bin.
 *
 * Format, all little-endian:
 * - bytes 0..7: magic `"PLFRAME\0"` (ASCII, NUL-terminated)
 * - bytes 8..11: int32 format version, currently [VERSION]
 * - bytes 12..15: int32 reserved, written as 0
 * - then one int64 per presented frame: the CLOCK_MONOTONIC timestamp in nanoseconds, in present order.
 *
 * A trailing partial entry (the app died mid-write) is ignored by [readFrames].
 * Writes go through one reused buffer; nothing is allocated per frame.
 */
class FramesWriter(file: File, bufferFrames: Int = 8192) : Closeable {
    private val channel: FileChannel = FileOutputStream(file).channel
    private val buffer: ByteBuffer = ByteBuffer.allocateDirect(bufferFrames * 8).order(ByteOrder.LITTLE_ENDIAN)

    var frameCount: Long = 0
        private set

    init {
        buffer.put(MAGIC).putInt(VERSION).putInt(0)
        flush()
    }

    fun append(timestamps: LongArray, count: Int) {
        for (i in 0 until count) {
            if (buffer.remaining() < 8) writeOut()
            buffer.putLong(timestamps[i])
        }
        frameCount += count
    }

    fun flush() = writeOut()

    private fun writeOut() {
        buffer.flip()
        while (buffer.hasRemaining()) channel.write(buffer)
        buffer.clear()
    }

    override fun close() {
        try {
            flush()
        } finally {
            channel.close()
        }
    }

    companion object {
        val MAGIC = byteArrayOf('P'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 'R'.code.toByte(), 'A'.code.toByte(), 'M'.code.toByte(), 'E'.code.toByte(), 0)
        const val VERSION = 1
        const val HEADER_BYTES = 16
    }
}

/** Reads a frames.bin written by [FramesWriter]; a missing file reads as no frames. */
fun readFrames(file: File): LongArray {
    if (!file.exists()) return LongArray(0)
    val bytes = file.readBytes()
    if (bytes.size < FramesWriter.HEADER_BYTES) throw IOException("frames.bin too short")
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val magic = ByteArray(8).also { buf.get(it) }
    if (!magic.contentEquals(FramesWriter.MAGIC)) throw IOException("frames.bin has a bad magic")
    val version = buf.getInt()
    if (version != FramesWriter.VERSION) throw IOException("frames.bin version $version is not supported")
    buf.getInt()
    val count = buf.remaining() / 8
    val out = LongArray(count)
    buf.asLongBuffer().get(out)
    return out
}
