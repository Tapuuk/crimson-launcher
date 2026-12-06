package com.phonelauncher.engine

import com.phonelauncher.engine.runtime.RuntimePins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.Hashtable
import java.util.concurrent.TimeUnit
import javax.naming.directory.InitialDirContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

class RuntimeXzDictTest {
    @Test
    fun readsTheDictionarySizeFromTheFirstBlockHeader() {
        for (dict in listOf(1 shl 20, 8 shl 20)) {
            val out = ByteArrayOutputStream()
            XZOutputStream(out, LZMA2Options().apply { dictSize = dict }).use { it.write(ByteArray(100)) }
            assertEquals(dict.toLong(), firstBlockDictSize(out.toByteArray()))
        }
        // Encoding with a larger dictionary needs hundreds of MB of heap, so these headers are written by hand.
        val stream = byteArrayOf(0xFD.toByte(), '7'.code.toByte(), 'z'.code.toByte(), 'X'.code.toByte(), 'Z'.code.toByte(), 0, 0, 4, 0, 0, 0, 0)
        fun block(dictByte: Int) = stream + byteArrayOf(2, 0, 0x21, 1, dictByte.toByte(), 0, 0, 0, 0, 0, 0, 0)
        assertEquals(12L shl 20, firstBlockDictSize(block(23)))
        assertEquals(64L shl 20, firstBlockDictSize(block(28)))
    }

    @Test
    fun everyPinnedArchiveFitsALowEndHeap() {
        for (pin in RuntimePins.ARM64 + RuntimePins.ARM) {
            val dict = firstBlockDictSize(fetchHead(listOf(pin.url) + pin.fallbackUrls))
            assertTrue("${pin.url} uses a ${dict shr 20} MiB dictionary", dict <= RuntimePins.MAX_XZ_DICT_BYTES)
        }
    }

    /**
     * The first 64 bytes of the first of [urls] whose host can be reached from this network.
     * Once a host has failed it is not tried again in the same run.
     */
    private fun fetchHead(urls: List<String>): ByteArray {
        var last: IOException? = null
        for (url in urls) {
            val host = URI(url).host
            if (host in deadHosts) continue
            try {
                return fetchHead(url)
            } catch (e: IOException) {
                if (!e.isUnreachable()) throw e
                deadHosts += host
                last = e
            }
        }
        if (last is UnknownHostException) assumeNoException("no network", last)
        throw last ?: IOException("no host reachable for ${urls.first()}")
    }

    private fun IOException.isUnreachable() = this is SocketTimeoutException || this is ConnectException || this is NoRouteToHostException || this is UnknownHostException

    private fun fetchHead(url: String): ByteArray {
        val request = Request.Builder().url(url).header("Range", "bytes=0-63").build()
        client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            return r.body.source().readByteArray(minOf(64L, r.body.contentLength().takeIf { it >= 0 } ?: 64L))
        }
    }

    private companion object {
        val deadHosts = mutableSetOf<String>()

        /**
         * Cloudflare answers differently per resolver, and some networks block part of its address space, so
         * the system answer is tried after the answers from a few public resolvers.
         */
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val system = runCatching { Dns.SYSTEM.lookup(hostname) }
                    val extra = listOf("9.9.9.9", "1.1.1.1", "8.8.8.8").flatMap { resolver ->
                        runCatching { aRecords(resolver, hostname) }.getOrDefault(emptyList())
                    }
                    val all = (extra + system.getOrDefault(emptyList())).distinct()
                    return all.ifEmpty { throw system.exceptionOrNull() ?: UnknownHostException(hostname) }
                }
            })
            .build()

        fun aRecords(resolver: String, host: String): List<InetAddress> {
            val env = Hashtable<String, String>().apply {
                put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory")
                put("java.naming.provider.url", "dns://$resolver")
                put("com.sun.jndi.dns.timeout.initial", "1500")
                put("com.sun.jndi.dns.timeout.retries", "1")
            }
            val ctx = InitialDirContext(env)
            try {
                val records = ctx.getAttributes(host, arrayOf("A"))["A"] ?: return emptyList()
                return records.getAll().toList().map { InetAddress.getByName(it.toString()) }
            } finally {
                ctx.close()
            }
        }
    }

    /** The LZMA2 dictionary size named in the xz stream's first block header (xz file format 1.0.4, 3.1 and 5.3.1). */
    private fun firstBlockDictSize(b: ByteArray): Long {
        require(b.size > 16 && b[0] == 0xFD.toByte() && String(b, 1, 5) == "7zXZ\u0000") { "not an xz stream" }
        var i = 12
        val flags = b[i + 1].toInt() and 0xFF
        i += 2
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val c = b[i++].toInt() and 0xFF
                v = v or ((c and 0x7F).toLong() shl shift)
                if (c < 0x80) return v
                shift += 7
            }
        }
        if (flags and 0x40 != 0) varint()
        if (flags and 0x80 != 0) varint()
        repeat((flags and 3) + 1) {
            val id = varint()
            val size = varint().toInt()
            if (id == 0x21L) {
                val bits = b[i].toInt() and 0x3F
                return if (bits == 40) 0xFFFF_FFFFL else (2L or (bits and 1).toLong()) shl (bits / 2 + 11)
            }
            i += size
        }
        error("no LZMA2 filter in the first block")
    }
}
