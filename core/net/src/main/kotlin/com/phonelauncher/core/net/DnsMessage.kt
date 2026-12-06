package com.phonelauncher.core.net

import java.io.ByteArrayOutputStream
import java.net.InetAddress

/** The A and AAAA records of one DNS answer and the shortest TTL among them. */
internal class DnsAnswer(val addresses: List<InetAddress>, val ttlSeconds: Long)

/** One SRV record (RFC 2782). */
internal data class SrvRecord(val priority: Int, val weight: Int, val port: Int, val target: String)

/** Just enough of RFC 1035 for a DNS-over-HTTPS lookup of IPv4 and IPv6 addresses, and for SRV answers. */
internal object DnsMessage {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_SRV = 33
    private const val CLASS_IN = 1

    fun encodeQuery(host: String, type: Int = TYPE_A): ByteArray {
        val out = ByteArrayOutputStream()
        // id 0 (RFC 8484 asks for it, so responses stay cacheable), recursion desired, one question
        listOf(0, 0x0100, 1, 0, 0, 0).forEach { out.write(it shr 8); out.write(it and 0xFF) }
        for (label in host.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size in 1..63) { "Bad DNS label in $host" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        listOf(type, CLASS_IN).forEach { out.write(it shr 8); out.write(it and 0xFF) }
        return out.toByteArray()
    }

    /** Null when [data] is not a successful answer. Records of other types (such as CNAME) are skipped. */
    fun decodeAnswer(data: ByteArray): DnsAnswer? {
        try {
            if (data.size < 12) return null
            val flags = u16(data, 2)
            if (flags and 0x8000 == 0 || flags and 0x000F != 0) return null
            val questions = u16(data, 4)
            val answers = u16(data, 6)
            var pos = 12
            repeat(questions) { pos = skipName(data, pos) + 4 }
            val found = mutableListOf<InetAddress>()
            var ttl = Long.MAX_VALUE
            repeat(answers) {
                pos = skipName(data, pos)
                val type = u16(data, pos)
                val cls = u16(data, pos + 2)
                val recordTtl = (u16(data, pos + 4).toLong() shl 16) or u16(data, pos + 6).toLong()
                val length = u16(data, pos + 8)
                pos += 10
                if (pos + length > data.size) return null
                if (cls == CLASS_IN && ((type == TYPE_A && length == 4) || (type == TYPE_AAAA && length == 16))) {
                    found += InetAddress.getByAddress(data.copyOfRange(pos, pos + length))
                    ttl = minOf(ttl, recordTtl)
                }
                pos += length
            }
            return if (found.isEmpty()) null else DnsAnswer(found, ttl)
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
    }

    /** The SRV records of a successful answer; empty when there are none or [data] is malformed. */
    fun decodeSrv(data: ByteArray): List<SrvRecord> {
        try {
            if (data.size < 12) return emptyList()
            val flags = u16(data, 2)
            if (flags and 0x8000 == 0 || flags and 0x000F != 0) return emptyList()
            var pos = 12
            repeat(u16(data, 4)) { pos = skipName(data, pos) + 4 }
            val found = mutableListOf<SrvRecord>()
            repeat(u16(data, 6)) {
                pos = skipName(data, pos)
                val type = u16(data, pos)
                val cls = u16(data, pos + 2)
                val length = u16(data, pos + 8)
                pos += 10
                if (pos + length > data.size) return emptyList()
                if (cls == CLASS_IN && type == TYPE_SRV && length >= 7) {
                    val target = readName(data, pos + 6)
                    if (target != null) found += SrvRecord(u16(data, pos), u16(data, pos + 2), u16(data, pos + 4), target)
                }
                pos += length
            }
            return found
        } catch (_: IndexOutOfBoundsException) {
            return emptyList()
        }
    }

    /** The record a client should try first: lowest priority, then highest weight. Null for the "." no-service target. */
    fun pickSrv(records: List<SrvRecord>): SrvRecord? =
        records.filter { it.target.isNotEmpty() && it.port != 0 }
            .minWithOrNull(compareBy<SrvRecord> { it.priority }.thenByDescending { it.weight })

    /** The dotted name at [start], following compression pointers; null on a pointer loop or an overlong name. */
    private fun readName(data: ByteArray, start: Int): String? {
        val labels = mutableListOf<String>()
        var pos = start
        var jumps = 0
        var total = 0
        while (true) {
            val len = data[pos].toInt() and 0xFF
            when {
                len == 0 -> return labels.joinToString(".")
                len and 0xC0 == 0xC0 -> {
                    if (++jumps > 32) return null
                    pos = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                }
                len and 0xC0 != 0 -> return null
                else -> {
                    total += len + 1
                    if (total > 255) return null
                    labels += String(data, pos + 1, len, Charsets.US_ASCII)
                    pos += len + 1
                }
            }
        }
    }

    private fun u16(data: ByteArray, at: Int) = ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)

    /** The position after the name at [start]: labels end at a zero byte, a pointer ends the name in two bytes. */
    private fun skipName(data: ByteArray, start: Int): Int {
        var pos = start
        while (true) {
            val len = data[pos].toInt() and 0xFF
            when {
                len == 0 -> return pos + 1
                len and 0xC0 == 0xC0 -> return pos + 2
                else -> pos += len + 1
            }
        }
    }
}
