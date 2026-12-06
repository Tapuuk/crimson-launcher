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

    private fun srvData(priority: Int, weight: Int, port: Int, target: ByteArray): ByteArray =
        ByteArrayOutputStream().also { u16(it, priority); u16(it, weight); u16(it, port); it.write(target) }.toByteArray()

    private fun nameBytes(host: String) = ByteArrayOutputStream().also { name(it, host) }.toByteArray()

    @Test
    fun srvAnswersDecodeWithPlainAndCompressedTargets() {
        // 0xC0 0x0C points back at the question name.
        val pointer = byteArrayOf(0xC0.toByte(), 12)
        val data = response(
            "_minecraft._tcp.example.org", 0,
            Triple(DnsMessage.TYPE_SRV, 60L, srvData(10, 5, 25570, nameBytes("mc.example.org"))),
            Triple(DnsMessage.TYPE_SRV, 60L, srvData(0, 1, 25565, pointer)),
            Triple(DnsMessage.TYPE_A, 60L, ip(1, 2, 3, 4)),
        )
        val records = DnsMessage.decodeSrv(data)
        assertEquals(
            listOf(SrvRecord(10, 5, 25570, "mc.example.org"), SrvRecord(0, 1, 25565, "_minecraft._tcp.example.org")),
            records,
        )
        assertEquals(records[1], DnsMessage.pickSrv(records))
    }

    @Test
    fun srvPickPrefersLowPriorityThenHighWeightAndSkipsNoService() {
        val records = listOf(SrvRecord(1, 1, 1, "a"), SrvRecord(1, 9, 2, "b"), SrvRecord(0, 0, 0, ""), SrvRecord(2, 99, 3, "c"))
        assertEquals("b", DnsMessage.pickSrv(records)!!.target)
        assertNull(DnsMessage.pickSrv(listOf(SrvRecord(0, 0, 0, ""))))
    }

    @Test
    fun srvFailuresAndBrokenDataDecodeToNothing() {
        assertEquals(emptyList<SrvRecord>(), DnsMessage.decodeSrv(response("_minecraft._tcp.x.org", 3)))
        assertEquals(emptyList<SrvRecord>(), DnsMessage.decodeSrv(ByteArray(5)))
        val loop = response("_minecraft._tcp.x.org", 0, Triple(DnsMessage.TYPE_SRV, 1L, srvData(0, 0, 1, byteArrayOf(0xC0.toByte(), 12))))
        // A target pointing at itself would loop forever without a jump limit.
        val selfPointing = loop.copyOf().also { val at = it.size - 2; it[at] = 0xC0.toByte(); it[at + 1] = at.toByte() }
        assertEquals(emptyList<SrvRecord>(), DnsMessage.decodeSrv(selfPointing))
        val truncated = loop.copyOf(loop.size - 1)
        assertEquals(emptyList<SrvRecord>(), DnsMessage.decodeSrv(truncated))
    }
}
