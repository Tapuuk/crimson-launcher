package com.phonelauncher.engine.runtime

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Reads ustar, GNU long-name/long-link and pax entries, which is what the runtime archives use. */
class TarReader(private val input: InputStream) {
    enum class Type { FILE, DIRECTORY, SYMLINK, HARDLINK, OTHER }

    class Entry(val name: String, val type: Type, val size: Long, val mode: Int, val linkName: String)

    private val header = ByteArray(BLOCK)
    private var remaining = 0L
    private var padding = 0L

    fun next(): Entry? {
        skip(remaining + padding)
        remaining = 0
        padding = 0
        var longName: String? = null
        var longLink: String? = null
        var paxPath: String? = null
        var paxLink: String? = null
        while (true) {
            if (!readBlock()) return null
            if (header.all { it.toInt() == 0 }) return null
            val typeFlag = header[156].toInt().toChar()
            val size = parseOctal(124, 12)
            when (typeFlag) {
                'L' -> { longName = readString(size); continue }
                'K' -> { longLink = readString(size); continue }
                'x' -> {
                    val pax = parsePax(readString(size))
                    pax["path"]?.let { paxPath = it }
                    pax["linkpath"]?.let { paxLink = it }
                    continue
                }
                'g' -> { readString(size); continue }
            }
            val prefix = if (isUstar()) cString(345, 155) else ""
            val baseName = cString(0, 100)
            val name = paxPath ?: longName ?: if (prefix.isNotEmpty()) "$prefix/$baseName" else baseName
            val link = paxLink ?: longLink ?: cString(157, 100)
            val type = when (typeFlag) {
                '0', '\u0000', '7' -> Type.FILE
                '5' -> Type.DIRECTORY
                '2' -> Type.SYMLINK
                '1' -> Type.HARDLINK
                else -> Type.OTHER
            }
            val dataSize = if (type == Type.FILE || type == Type.OTHER) size else 0
            remaining = dataSize
            padding = (BLOCK - dataSize % BLOCK) % BLOCK
            return Entry(name, type, dataSize, parseOctal(100, 8).toInt(), link)
        }
    }

    /** Streams the current entry's data. */
    fun copyTo(out: java.io.OutputStream) {
        val buf = ByteArray(64 * 1024)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Truncated tar entry")
            out.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun readString(size: Long): String {
        val bytes = ByteArray(size.toInt())
        readFully(bytes)
        skip((BLOCK - size % BLOCK) % BLOCK)
        return String(bytes, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun parsePax(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        val bytes = text.toByteArray(Charsets.UTF_8)
        while (i < bytes.size) {
            val space = (i until bytes.size).firstOrNull { bytes[it] == ' '.code.toByte() } ?: break
            val len = String(bytes, i, space - i).toIntOrNull() ?: break
            val record = String(bytes, space + 1, len - (space - i) - 2, Charsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun isUstar() = String(header, 257, 5, Charsets.US_ASCII) == "ustar"

    private fun cString(offset: Int, len: Int): String {
        var end = offset
        while (end < offset + len && header[end].toInt() != 0) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseOctal(offset: Int, len: Int): Long {
        if (header[offset].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in offset + 1 until offset + len) v = (v shl 8) or (header[i].toLong() and 0xFF)
            return v
        }
        var v = 0L
        for (i in offset until offset + len) {
            val c = header[i].toInt().toChar()
            if (c == ' ' || c == '\u0000') { if (v != 0L) break else continue }
            if (c !in '0'..'7') throw IOException("Bad tar header number")
            v = v * 8 + (c - '0')
        }
        return v
    }

    private fun readBlock(): Boolean {
        var off = 0
        while (off < BLOCK) {
            val n = input.read(header, off, BLOCK - off)
            if (n < 0) { if (off == 0) return false else throw EOFException("Truncated tar header") }
            off += n
        }
        return true
    }

    private fun readFully(b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) throw EOFException("Truncated tar")
            off += n
        }
    }

    private fun skip(n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) throw EOFException("Truncated tar")
            left -= r
        }
    }

    companion object {
        private const val BLOCK = 512

        /** Resolves an entry name under [root], refusing names that escape it. */
        fun safeChild(root: File, name: String): File {
            val clean = name.removePrefix("./").trimEnd('/')
            val f = File(root, clean).canonicalFile
            val r = root.canonicalFile
            if (f != r && !f.path.startsWith(r.path + File.separator)) throw IOException("Tar entry escapes target: $name")
            return f
        }
    }
}
