package com.phonelauncher.engine

import com.phonelauncher.engine.frames.CompatLibs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CompatLibsTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Seg(val type: Int, val vaddr: Long, val memsz: Long, val align: Long, val flags: Int = 0)

    private fun elf(name: String, vararg segs: Seg): File {
        val buf = ByteBuffer.allocate(64 + 56 * segs.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1))
        buf.putLong(32, 64).putShort(54, 56).putShort(56, segs.size.toShort())
        segs.forEachIndexed { i, s ->
            val b = 64 + i * 56
            buf.putInt(b, s.type).putInt(b + 4, s.flags).putLong(b + 16, s.vaddr).putLong(b + 40, s.memsz).putLong(b + 48, s.align)
        }
        return File(tmp.root, name).apply { parentFile.mkdirs(); writeBytes(buf.array()) }
    }

    @Test fun flagsFourKilobyteSegmentsAndUnalignedRelro() {
        val load16k = Seg(1, 0, 0x8000, 0x4000)
        val aligned = elf("lib/libok.so", load16k, Seg(0x6474e552, 0x4000, 0x4000, 1))
        val small = elf("lib/libsmall.so", Seg(1, 0, 0x8000, 0x1000))
        val relro = elf("jli/librelro.so", load16k, Seg(1, 0x8000, 0x3000, 0x4000, flags = 6), Seg(0x6474e552, 0x8000, 0x1800, 1))
        // RELRO ends mid-page but the next writable segment starts on the following page, as lld lays out 16 KB libraries.
        val relroAlone = elf("lib/librelroalone.so", load16k, Seg(1, 0x8000, 0x1800, 0x4000, flags = 6),
            Seg(1, 0xc580, 0x1000, 0x4000, flags = 6), Seg(0x6474e552, 0x8000, 0x1800, 1))
        File(tmp.root, "lib/notes.txt").writeText("x")

        assertFalse(CompatLibs.needsCompat(aligned, 16384))
        assertTrue(CompatLibs.needsCompat(small, 16384))
        assertTrue(CompatLibs.needsCompat(relro, 16384))
        assertFalse(CompatLibs.needsCompat(relroAlone, 16384))
        // RELRO ends mid-page and the next segment in that page is read-only, so nothing writable becomes read-only.
        val relroBeforeReadOnly = elf("lib/librelroro.so", load16k, Seg(1, 0x8000, 0x1800, 0x4000, flags = 6),
            Seg(1, 0x9800, 0x1000, 0x4000, flags = 4), Seg(0x6474e552, 0x8000, 0x1800, 1))
        assertFalse(CompatLibs.needsCompat(relroBeforeReadOnly, 16384))
        assertFalse("4 KB pages need no compat", CompatLibs.needsCompat(small, 4096))
        assertEquals(setOf(small, relro), CompatLibs.find(listOf(tmp.root), 16384).toSet())
        assertEquals("jli/librelro.so", CompatLibs.ignoreName(relro))
    }

    @Test fun ignoresFilesThatAreNotElf() {
        val junk = File(tmp.root, "libjunk.so").apply { writeText("not an elf") }
        assertFalse(CompatLibs.needsCompat(junk, 16384))
    }
}
