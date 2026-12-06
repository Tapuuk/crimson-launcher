package com.phonelauncher.engine.frames

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Finds shared libraries the linker can only load in 16 KB page-size compat mode. */
object CompatLibs {
    private const val PT_LOAD = 1
    private const val PT_GNU_RELRO = 0x6474e552
    private const val PF_W = 2

    private class Seg(val type: Int, val flags: Int, val vaddr: Long, val memsz: Long, val align: Long)

    fun find(dirs: List<File>, pageSize: Long): List<File> =
        dirs.flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.toList() }
            .filter { needsCompat(it, pageSize) }

    /**
     * True when a load segment is aligned below [pageSize], or the RELRO region ends inside a page that a writable
     * load segment continues into (the linker would make that data read-only), as natives/tools/check-align.py checks.
     */
    fun needsCompat(file: File, pageSize: Long): Boolean = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val ident = ByteArray(64)
            if (raf.read(ident) < 64) return false
            if (ident[0] != 0x7f.toByte() || ident[1] != 'E'.code.toByte() || ident[4] != 2.toByte()) return false
            val head = ByteBuffer.wrap(ident).order(ByteOrder.LITTLE_ENDIAN)
            val phoff = head.getLong(32)
            val phentsize = head.getShort(54).toInt() and 0xffff
            val phnum = head.getShort(56).toInt() and 0xffff
            val table = ByteArray(phentsize * phnum)
            raf.seek(phoff)
            raf.readFully(table)
            val ph = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
            val segs = (0 until phnum).map { i ->
                val b = i * phentsize
                Seg(ph.getInt(b), ph.getInt(b + 4), ph.getLong(b + 16), ph.getLong(b + 40), ph.getLong(b + 48))
            }
            val loads = segs.filter { it.type == PT_LOAD }
            if (loads.any { it.align < pageSize }) return true
            segs.filter { it.type == PT_GNU_RELRO }.any { relro ->
                val end = relro.vaddr + relro.memsz
                val pageEnd = (end + pageSize - 1) / pageSize * pageSize
                end % pageSize != 0L && loads.any { it.flags and PF_W != 0 && it.vaddr + it.memsz > end && it.vaddr < pageEnd }
            }
        }
    }.getOrDefault(false)

    /**
     * A name bytehook matches as a path suffix. The linker may report /data/data/... or /data/user/0/...
     * for the same file, so the leading directories are left out.
     */
    fun ignoreName(file: File): String = "${file.parentFile?.name}/${file.name}"
}
