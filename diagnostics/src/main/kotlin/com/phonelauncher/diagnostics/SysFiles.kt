package com.phonelauncher.diagnostics

import java.io.File
import java.io.FileInputStream

/** Reads small /proc and /sys files through one reused buffer. Every read fails soft to null. */
internal class SysFiles {
    private val buf = ByteArray(4096)

    fun readText(path: String): String? = read(path)?.let { String(buf, 0, it, Charsets.US_ASCII) }

    /** The first unsigned integer in the file. */
    fun readLong(path: String): Long? {
        val n = read(path) ?: return null
        return firstLong(0, n)
    }

    /** The first two unsigned integers in the file. */
    fun readTwoLongs(path: String, out: LongArray): Boolean {
        val n = read(path) ?: return false
        var i = 0
        for (k in 0 until 2) {
            while (i < n && !isDigit(buf[i])) i++
            if (i >= n) return false
            var v = 0L
            while (i < n && isDigit(buf[i])) {
                v = v * 10 + (buf[i] - '0'.code.toByte())
                i++
            }
            out[k] = v
        }
        return true
    }

    fun exists(path: String): Boolean = File(path).canRead()

    private fun read(path: String): Int? = try {
        FileInputStream(path).use { s ->
            var total = 0
            while (total < buf.size) {
                val r = s.read(buf, total, buf.size - total)
                if (r <= 0) break
                total += r
            }
            total
        }
    } catch (_: Exception) {
        null
    }

    private fun firstLong(from: Int, to: Int): Long? {
        var i = from
        while (i < to && !isDigit(buf[i])) i++
        if (i >= to) return null
        var v = 0L
        while (i < to && isDigit(buf[i])) {
            v = v * 10 + (buf[i] - '0'.code.toByte())
            i++
        }
        return v
    }

    private fun isDigit(b: Byte) = b >= '0'.code.toByte() && b <= '9'.code.toByte()
}

internal object ProcParse {
    /** VmRSS in kB and Threads from /proc/<pid>/status. */
    fun statusField(status: String, key: String): Long? {
        val start = status.indexOf("$key:")
        if (start < 0) return null
        val end = status.indexOf('\n', start).let { if (it < 0) status.length else it }
        return status.substring(start + key.length + 1, end).trim().split(' ', '\t').firstOrNull()?.toLongOrNull()
    }

    /** utime + stime in clock ticks from /proc/<pid>/stat. */
    fun cpuTicks(stat: String): Long? {
        val close = stat.lastIndexOf(')')
        if (close < 0) return null
        val f = stat.substring(close + 1).trim().split(' ')
        // f[0] is field 3 (state); utime and stime are fields 14 and 15.
        val utime = f.getOrNull(11)?.toLongOrNull() ?: return null
        val stime = f.getOrNull(12)?.toLongOrNull() ?: return null
        return utime + stime
    }

    /** CPU indexes from a /sys/devices/system/cpu/present list such as "0-3,4-7". */
    fun cpuList(text: String): List<Int> =
        text.trim().split(',').filter { it.isNotBlank() }.flatMap { part ->
            val ends = part.split('-').mapNotNull { it.trim().toIntOrNull() }
            when (ends.size) {
                1 -> listOf(ends[0])
                2 -> (ends[0]..ends[1]).toList()
                else -> emptyList()
            }
        }
}
