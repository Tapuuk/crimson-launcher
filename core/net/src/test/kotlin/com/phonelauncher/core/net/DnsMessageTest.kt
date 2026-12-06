package com.phonelauncher.core.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class DnsMessageTest {
    private fun u16(out: ByteArrayOutputStream, v: Int) { out.write(v shr 8); out.write(v and 0xFF) }

    private fun u32(out: ByteArrayOutputStream, v: Long) { u16(out, (v shr 16).toInt()); u16(out, (v and 0xFFFF).toInt()) }

    private fun name(out: ByteArrayOutputStream, host: String) {
        host.split('.').forEach { out.write(it.length); out.write(it.toByteArray()) }
        out.write(0)
    }

    /** A response to [host] whose answers are given as (type, ttl, rdata) and named by a pointer back to the question. */
    private fun response(host: String, rcode: Int = 0, vararg answers: Triple<Int, Long, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        u16(out, 0); u16(out, 0x8180 or rcode); u16(out, 1); u16(out, answers.size); u16(out, 0); u16(out, 0)
        name(out, host); u16(out, 1); u16(out, 1)
        for ((type, ttl, data) in answers) {
            out.write(0xC0); out.write(12)
            u16(out, type); u16(out, 1); u32(out, ttl); u16(out, data.size); out.write(data)
        }
        return out.toByteArray()
    }

    private fun ip(a: Int, b: Int, c: Int, d: Int) = byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    @Test
    fun queryAsksForTheARecordOfEachLabel() {
        val q = DnsMessage.encodeQuery("meta.fabricmc.net")
        val expected = ByteArrayOutputStream().also {
            u16(it, 0); u16(it, 0x0100); u16(it, 1); u16(it, 0); u16(it, 0); u16(it, 0)
            name(it, "meta.fabricmc.net"); u16(it, 1); u16(it, 1)
        }.toByteArray()
        assertArrayEquals(expected, q)
    }

    @Test
    fun answerGivesTheIpv4AddressesAndTheShortestTtl() {
        val a = DnsMessage.decodeAnswer(
            response(
                "meta.fabricmc.net",
                answers = arrayOf(Triple(1, 300L, ip(172, 67, 151, 177)), Triple(1, 120L, ip(104, 21, 33, 240))),
            ),
        )!!
        assertEquals(listOf("172.67.151.177", "104.21.33.240"), a.addresses.map { it.hostAddress })
        assertEquals(120L, a.ttlSeconds)
    }

    @Test
    fun otherRecordTypesAreSkipped() {
        val cname = ByteArrayOutputStream().also { name(it, "x.example") }.toByteArray()
        val a = DnsMessage.decodeAnswer(
            response("a.example", answers = arrayOf(Triple(5, 60L, cname), Triple(1, 60L, ip(1, 2, 3, 4)))),
        )!!
        assertEquals(listOf("1.2.3.4"), a.addresses.map { it.hostAddress })
    }

    @Test
    fun failedOrEmptyOrBrokenAnswersAreNull() {
        assertNull(DnsMessage.decodeAnswer(response("a.example", rcode = 3)))
        assertNull(DnsMessage.decodeAnswer(response("a.example")))
        assertNull(DnsMessage.decodeAnswer(ByteArray(5)))
        val whole = response("a.example", answers = arrayOf(Triple(1, 60L, ip(1, 2, 3, 4))))
        assertNull(DnsMessage.decodeAnswer(whole.copyOf(whole.size - 2)))
    }

    @Test
    fun aaaaRecordsAreDecodedAndAsked() {
        val v6 = ByteArray(16).also { it[0] = 0x26; it[1] = 0x06; it[15] = 1 }
        val a = DnsMessage.decodeAnswer(response("a.example", answers = arrayOf(Triple(28, 60L, v6))))!!
        assertEquals(listOf("2606:0:0:0:0:0:0:1"), a.addresses.map { it.hostAddress })
        val query = DnsMessage.encodeQuery("a.example", DnsMessage.TYPE_AAAA)
        assertEquals(28, ((query[query.size - 4].toInt() and 0xFF) shl 8) or (query[query.size - 3].toInt() and 0xFF))
    }
}
