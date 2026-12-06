package com.phonelauncher.engine

import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream

/** Writes small ustar archives, with GNU long names and pax paths, for the installer tests. */
class TarBuilder {
    private val out = ByteArrayOutputStream()

    fun file(name: String, content: ByteArray, mode: Int = 420): TarBuilder = entry(name, '0', content, mode)
    fun dir(name: String): TarBuilder = entry(name, '5', ByteArray(0), 493)
    fun symlink(name: String, target: String): TarBuilder = entry(name, '2', ByteArray(0), 511, target)

    fun gnuLongName(name: String, content: ByteArray): TarBuilder {
        entry("././@LongLink", 'L', name.toByteArray() + 0)
        return entry(name.take(99), '0', content, 420)
    }

    fun paxPath(name: String, content: ByteArray): TarBuilder {
        val record = paxRecord("path", name)
        entry("PaxHeaders/x", 'x', record.toByteArray())
        return entry("short-name", '0', content, 420)
    }

    private fun paxRecord(key: String, value: String): String {
        val body = " $key=$value\n"
        var len = body.length + 2
        while ((len.toString() + body).length != len) len = (len.toString() + body).length
        return len.toString() + body
    }

    private fun entry(name: String, type: Char, content: ByteArray, mode: Int = 420, link: String = ""): TarBuilder {
        val h = ByteArray(512)
        put(h, 0, name.toByteArray(), 100)
        put(h, 100, octal(mode.toLong(), 8), 8)
        put(h, 108, octal(0, 8), 8)
        put(h, 116, octal(0, 8), 8)
        put(h, 124, octal(content.size.toLong(), 12), 12)
        put(h, 136, octal(0, 12), 12)
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = type.code.toByte()
        put(h, 157, link.toByteArray(), 100)
        put(h, 257, "ustar\u000000".toByteArray(), 8)
        val sum = h.sumOf { it.toInt() and 0xFF }
        put(h, 148, octal(sum.toLong(), 7), 7)
        out.write(h)
        out.write(content)
        val pad = (512 - content.size % 512) % 512
        out.write(ByteArray(pad))
        return this
    }

    private fun octal(v: Long, width: Int): ByteArray = (v.toString(8).padStart(width - 1, '0') + "\u0000").toByteArray()

    private fun put(h: ByteArray, off: Int, src: ByteArray, max: Int) = System.arraycopy(src, 0, h, off, minOf(src.size, max))

    fun tar(): ByteArray {
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    fun tarXz(): ByteArray {
        val bytes = ByteArrayOutputStream()
        XZOutputStream(bytes, LZMA2Options()).use { it.write(tar()) }
        return bytes.toByteArray()
    }
}
