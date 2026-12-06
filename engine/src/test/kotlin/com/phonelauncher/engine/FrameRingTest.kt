package com.phonelauncher.engine

import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.engine.frames.RingLayout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors pl_ring_offer / pl_ring_drain in frame_ring.c: a power-of-two ring with free-running 64-bit
 * indices; a full ring overwrites the oldest timestamp, and the consumer counts the ones it never saw as dropped;
 * the first offered timestamp is kept.
 */
class RingModel(override val capacity: Int) : FrameTimeSource {
    init { require(capacity > 0 && capacity and (capacity - 1) == 0) }
    private val entries = LongArray(capacity)
    var writeIdx = 0L
    var readIdx = 0L
    private var dropped = 0L
    var firstFrameNs = 0L

    fun offer(ts: Long) {
        entries[(writeIdx and (capacity - 1).toLong()).toInt()] = ts
        writeIdx++
        if (firstFrameNs == 0L) firstFrameNs = ts
    }

    override fun drain(out: LongArray): Int {
        if (writeIdx - readIdx > capacity) {
            dropped += writeIdx - capacity - readIdx
            readIdx = writeIdx - capacity
        }
        val n = minOf(writeIdx - readIdx, out.size.toLong()).toInt()
        for (i in 0 until n) out[i] = entries[((readIdx + i) and (capacity - 1).toLong()).toInt()]
        readIdx += n
        return n
    }

    override fun droppedCount(): Long = dropped
}

class FrameRingTest {
    @Test
    fun drainsInOrderAndOnlyWhatIsPending() {
        val r = RingModel(8)
        (1L..5L).forEach(r::offer)
        val out = LongArray(3)
        assertEquals(3, r.drain(out))
        assertArrayEquals(longArrayOf(1, 2, 3), out)
        assertEquals(2, r.drain(out))
        assertEquals(4L, out[0]); assertEquals(5L, out[1])
        assertEquals(0, r.drain(out))
    }

    @Test
    fun aFullRingOverwritesTheOldestAndCountsThem() {
        val r = RingModel(4)
        (1L..7L).forEach(r::offer)
        val out = LongArray(16)
        assertEquals(4, r.drain(out))
        assertArrayEquals(longArrayOf(4, 5, 6, 7), out.copyOf(4))
        assertEquals(3, r.droppedCount())
        r.offer(8)
        assertEquals(1, r.drain(out))
        assertEquals(8L, out[0])
    }

    @Test
    fun wrapsAroundManyTimes() {
        val r = RingModel(4)
        val out = LongArray(4)
        var next = 1L
        repeat(1000) {
            repeat(3) { r.offer(next++) }
            assertEquals(3, r.drain(out))
            assertEquals(next - 3, out[0])
            assertEquals(next - 1, out[2])
        }
        assertEquals(0, r.droppedCount())
        assertEquals(1L, r.firstFrameNs)
    }

    @Test
    fun headerLayoutMatchesTheNativeStruct() {
        var dir: java.io.File? = java.io.File("").absoluteFile
        while (dir != null && !java.io.File(dir, "src/main/jni/frame_ring.h").isFile) dir = dir.parentFile
        val header = java.io.File(dir ?: java.io.File("engine"), "src/main/jni/frame_ring.h").readText()
        fun nativeOffset(field: String): Int {
            val m = Regex("""\b$field;\s*/\*\s*(?:offset\s*)?(\d+)\s*\*/""").find(header) ?: error("$field not documented in frame_ring.h")
            return m.groupValues[1].toInt()
        }
        assertEquals(nativeOffset("write_idx"), RingLayout.OFF_WRITE_IDX)
        assertEquals(nativeOffset("read_idx"), RingLayout.OFF_READ_IDX)
        assertEquals(nativeOffset("dropped"), RingLayout.OFF_DROPPED)
        assertEquals(nativeOffset("first_frame_ns"), RingLayout.OFF_FIRST_FRAME_NS)
        assertEquals(nativeOffset("context_ns"), RingLayout.OFF_CONTEXT_NS)
        assertEquals(nativeOffset("source"), RingLayout.OFF_SOURCE)
        assertEquals(nativeOffset("hook_flags"), RingLayout.OFF_HOOK_FLAGS)
        assertEquals(nativeOffset("surface_first_ns"), RingLayout.OFF_SURFACE_FIRST_NS)
        assertEquals(nativeOffset("surface_frames"), RingLayout.OFF_SURFACE_FRAMES)
        assertTrue(header.contains("#define PL_RING_HEADER_BYTES ${RingLayout.HEADER_BYTES}u"))
        assertTrue(header.contains("#define PL_RING_MAGIC 0x${Integer.toHexString(RingLayout.MAGIC).uppercase()}u"))
        assertEquals(0, FrameTimeSource.RING_CAPACITY and (FrameTimeSource.RING_CAPACITY - 1))
    }
}
