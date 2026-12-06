package com.phonelauncher.diagnostics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FramesFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun roundTripAcrossBufferBoundaries() {
        val file = tmp.newFile("frames.bin")
        val frames = LongArray(10_000) { 1_000_000_000L + it * 16_666_667L }
        FramesWriter(file, bufferFrames = 64).use { w ->
            var i = 0
            val chunk = LongArray(777)
            while (i < frames.size) {
                val n = minOf(chunk.size, frames.size - i)
                System.arraycopy(frames, i, chunk, 0, n)
                w.append(chunk, n)
                i += n
            }
            assertEquals(10_000L, w.frameCount)
        }
        assertArrayEquals(frames, readFrames(file))
        assertEquals(16L + 10_000 * 8, file.length())
    }

    @Test
    fun headerIsMagicVersionReservedLittleEndian() {
        val file = tmp.newFile("frames.bin")
        FramesWriter(file).use { it.append(longArrayOf(0x0102030405060708L), 1) }
        val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(8).also { b.get(it) }
        assertEquals("PLFRAME\u0000", String(magic, Charsets.US_ASCII))
        assertEquals(1, b.getInt())
        assertEquals(0, b.getInt())
        assertEquals(0x08.toByte(), file.readBytes()[16])
        assertEquals(0x0102030405060708L, b.getLong())
    }

    @Test
    fun partialTrailingEntryIsIgnored() {
        val file = tmp.newFile("frames.bin")
        FramesWriter(file).use { it.append(longArrayOf(1, 2, 3), 3) }
        file.appendBytes(byteArrayOf(9, 9, 9))
        assertArrayEquals(longArrayOf(1, 2, 3), readFrames(file))
    }

    @Test
    fun missingFileIsEmpty() {
        assertEquals(0, readFrames(File(tmp.root, "none.bin")).size)
    }

    @Test(expected = IOException::class)
    fun badMagicIsRejected() {
        val file = tmp.newFile("frames.bin")
        file.writeBytes(ByteArray(24))
        readFrames(file)
    }
}
