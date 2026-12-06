package com.phonelauncher.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * LWJGL 3.3.3's GL JNI functions read their entry point from GLCapabilities' address table by a slot compiled into
 * liblwjgl_opengl.so. Both ABIs share one merged jar, so its slots must match the arm64 and the armv7 library alike.
 */
class Lwjgl333CapsAbiTest {
    private val root = File(System.getProperty("pl.engineAssets") ?: error("pl.engineAssets is not set"))

    @Test fun `the shipped GLCapabilities slots match liblwjgl_opengl on both ABIs`() {
        val caps = ZipFile(File(root, "components/lwjgl3/3.3.3/lwjgl-3.3.3-merged-modules.jar")).use { zip ->
            zip.getInputStream(zip.getEntry("org/lwjgl/opengl/GLCapabilities.class")).readBytes()
        }
        val slots = capsSlots(caps)
        for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
            val so = native("components/lwjgl-3.3.3-natives/$abi/liblwjgl_opengl.so").readBytes()
            for ((cls, fn) in PROBES) {
                val jar = slots[fn] ?: error("$fn is not set in GLCapabilities")
                assertEquals("$abi $cls.$fn", jar, nativeSlot(so, "Java_org_lwjgl_opengl_${cls}_$fn"))
            }
        }
    }

    /** A library deduplicated across LWJGL versions is listed in lwjgl-shared-natives.txt as `dropped=kept`. */
    private fun native(path: String): File {
        val shared = File(root, EngineFiles.SHARED_NATIVES).takeIf { it.isFile }?.readLines().orEmpty()
        val kept = shared.firstNotNullOfOrNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 && it[0] == path }?.get(1) }
        return File(root, kept ?: path).also { assertTrue("$it", it.isFile) }
    }

    /** Field name to the slot GLCapabilities' constructor reads it from: `sipush N; invokevirtual get(I)J; putfield f`. */
    private fun capsSlots(cls: ByteArray): Map<String, Int> {
        val input = DataInputStream(cls.inputStream())
        check(input.readInt() == 0xCAFEBABE.toInt())
        input.skipBytes(4)
        val count = input.readUnsignedShort()
        val utf = arrayOfNulls<String>(count)
        val refs = IntArray(count)
        var i = 1
        while (i < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf[i] = input.readUTF()
                3, 4 -> input.skipBytes(4)
                5, 6 -> { input.skipBytes(8); i++ }
                7, 8, 16, 19, 20 -> input.skipBytes(2)
                9, 10, 11, 12, 17, 18 -> refs[i] = input.readInt()
                15 -> input.skipBytes(3)
                else -> error("constant pool tag $tag")
            }
            i++
        }
        fun fieldName(ref: Int): String? = utf.getOrNull(refs[refs[ref] and 0xffff] ushr 16)
        val out = HashMap<String, Int>()
        for (p in 0 until cls.size - 8) {
            val sipush = cls[p] == 0x11.toByte() && cls[p + 3] == 0xb6.toByte() && cls[p + 6] == 0xb5.toByte()
            if (!sipush) continue
            val ref = ((cls[p + 7].toInt() and 0xff) shl 8) or (cls[p + 8].toInt() and 0xff)
            val name = if (ref in 1 until count) runCatching { fieldName(ref) }.getOrNull() else null
            if (name != null) out[name] = ((cls[p + 1].toInt() and 0xff) shl 8) or (cls[p + 2].toInt() and 0xff)
        }
        return out
    }

    /**
     * The table slot a JNI function loads its GL entry point from: the address table's byte offset is the largest
     * `ldr Xt, [Xn, #imm]` on arm64, and the first `movw` on armv7 (ARM state).
     */
    private fun nativeSlot(so: ByteArray, symbol: String): Int {
        val elf = ByteBuffer.wrap(so).order(ByteOrder.LITTLE_ENDIAN)
        val is64 = so[4].toInt() == 2
        val (addr, offset) = symbolOffset(elf, is64, symbol)
        if (is64) {
            var best = -1
            for (k in 0 until 16) {
                val insn = elf.getInt(offset + 4 * k)
                if (insn and 0xFFFFFC1F.toInt() == 0xD61F0000.toInt()) break
                if (insn and 0xFFC00000.toInt() == 0xF9400000.toInt()) best = maxOf(best, ((insn ushr 10) and 0xFFF) * 8)
            }
            check(best > 0) { "no table load in $symbol" }
            return best / 8
        }
        check(addr and 1L == 0L) { "$symbol is Thumb code" }
        for (k in 0 until 16) {
            val insn = elf.getInt(offset + 4 * k)
            if (insn and 0x0FF00000 == 0x03000000) return (((insn ushr 4) and 0xF000) or (insn and 0xFFF)) / 4
        }
        error("no movw in $symbol")
    }

    private fun symbolOffset(elf: ByteBuffer, is64: Boolean, symbol: String): Pair<Long, Int> {
        fun word(at: Int): Long = if (is64) elf.getLong(at) else elf.getInt(at).toLong() and 0xffffffffL
        val shoff = word(if (is64) 0x28 else 0x20).toInt()
        val shentsize = elf.getShort(if (is64) 0x3A else 0x2E).toInt()
        val shnum = elf.getShort(if (is64) 0x3C else 0x30).toInt()
        class Section(val type: Int, val addr: Long, val offset: Int, val size: Long, val link: Int)
        val sections = (0 until shnum).map { n ->
            val at = shoff + n * shentsize
            if (is64) Section(elf.getInt(at + 4), elf.getLong(at + 0x10), elf.getLong(at + 0x18).toInt(), elf.getLong(at + 0x20), elf.getInt(at + 0x28))
            else Section(elf.getInt(at + 4), word(at + 0x0C), elf.getInt(at + 0x10), word(at + 0x14), elf.getInt(at + 0x18))
        }
        val dynsym = sections.first { it.type == 11 }
        val strtab = sections[dynsym.link]
        val entsize = if (is64) 24 else 16
        for (n in 0 until (dynsym.size / entsize).toInt()) {
            val at = dynsym.offset + n * entsize
            val nameAt = strtab.offset + elf.getInt(at)
            val end = generateSequence(nameAt) { it + 1 }.first { elf.get(it) == 0.toByte() }
            if (String(elf.array(), nameAt, end - nameAt) != symbol) continue
            val value = if (is64) elf.getLong(at + 8) else word(at + 4)
            val code = value and 1L.inv()
            val text = sections.first { it.type == 1 && code >= it.addr && code < it.addr + it.size }
            return value to (text.offset + (code - text.addr)).toInt()
        }
        error("$symbol not exported")
    }

    private companion object {
        /** Last slot before EXT_framebuffer_blit_layers, the first after it, and one near the end of the table. */
        val PROBES = listOf(
            "EXTFramebufferBlit" to "glBlitFramebufferEXT",
            "EXTFramebufferObject" to "glBindFramebufferEXT",
            "NVViewportSwizzle" to "glViewportSwizzleNV",
        )
    }
}
