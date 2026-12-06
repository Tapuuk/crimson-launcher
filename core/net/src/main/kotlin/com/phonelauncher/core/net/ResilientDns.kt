package com.phonelauncher.core.net

import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import com.phonelauncher.core.model.LauncherLog
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One DNS-over-HTTPS server: its URL, and the addresses to reach it on without a DNS lookup of its own. */
internal class DohServer(val url: String, val bootstrap: Map<String, List<InetAddress>>)

internal fun inet(vararg octets: Int): InetAddress = InetAddress.getByAddress(ByteArray(4) { octets[it].toByte() })

internal val DEFAULT_DOH_SERVERS = listOf(
    DohServer(
        "https://dns.quad9.net/dns-query",
        mapOf("dns.quad9.net" to listOf(inet(9, 9, 9, 9), inet(149, 112, 112, 112))),
    ),
    DohServer("https://1.1.1.1/dns-query", emptyMap()),
)

/**
 * Looks hosts up over DNS-over-HTTPS (RFC 8484, binary form): the A and AAAA records from every one of [servers],
 * asked at once, and joined without repeats. Answers are cached for their TTL, kept between [MIN_TTL_SECONDS] and
 * [MAX_TTL_SECONDS]; a lookup nobody answered is cached for [FAILURE_TTL_SECONDS] so a blocked resolver doesn't
 * add a delay to every call.
 */
internal open class DohResolver(
    private val servers: List<DohServer> = DEFAULT_DOH_SERVERS,
    private val client: OkHttpClient = dohClient(servers),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val addresses: List<InetAddress>, val expiresAtMillis: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    open fun lookup(host: String): List<InetAddress> {
        val cached = cache[host]
        if (cached != null && cached.expiresAtMillis > nowMillis()) return cached.addresses
        val queries = listOf(DnsMessage.TYPE_A, DnsMessage.TYPE_AAAA).map {
            Base64.getUrlEncoder().withoutPadding().encodeToString(DnsMessage.encodeQuery(host, it))
        }
        val pending = servers.flatMap { server -> queries.map { query -> POOL.submit(Callable { ask(server, query) }) } }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS)
        var interrupted = false
        val answers = pending.mapNotNull { future ->
            if (interrupted) {
                future.cancel(true)
                return@mapNotNull null
            }
            try {
                future.get((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                interrupted = true
                future.cancel(true)
                null
            } catch (_: Exception) {
                future.cancel(true)
                null
            }
        }
        if (interrupted && answers.isEmpty()) return emptyList()
        if (answers.isEmpty()) {
            cache[host] = Entry(emptyList(), nowMillis() + FAILURE_TTL_SECONDS * 1000)
            return emptyList()
        }
        val addresses = answers.flatMap { it.addresses }.distinct()
        val ttl = answers.minOf { it.ttlSeconds }.coerceIn(MIN_TTL_SECONDS, MAX_TTL_SECONDS)
        cache[host] = Entry(addresses, nowMillis() + ttl * 1000)
        return addresses
    }

    private fun ask(server: DohServer, query: String): DnsAnswer? {
        val request = Request.Builder()
            .url(server.url.toHttpUrl().newBuilder().addQueryParameter("dns", query).build())
            .header("Accept", "application/dns-message")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = readCappedBytes(response.body) ?: return null
                DnsMessage.decodeAnswer(bytes)
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun readCappedBytes(body: ResponseBody): ByteArray? {
        if (body.contentLength() > MAX_DOH_RESPONSE_BYTES) return null
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val toRead = minOf(buffer.size, MAX_DOH_RESPONSE_BYTES - total + 1)
            val n = input.read(buffer, 0, toRead)
            if (n < 0) break
            total += n
            if (total > MAX_DOH_RESPONSE_BYTES) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        const val MIN_TTL_SECONDS = 60L
        const val MAX_TTL_SECONDS = 600L
        const val FAILURE_TTL_SECONDS = 60L
        internal const val MAX_DOH_RESPONSE_BYTES = 64 * 1024
        private const val WAIT_MILLIS = 3_000L
        private val POOL = Executors.newCachedThreadPool { r -> Thread(r, "doh").apply { isDaemon = true } }
    }
}

/** Reaches only the DoH servers, by their bootstrap addresses, so it needs no system lookup and can't be pointed elsewhere. */
internal fun dohClient(servers: List<DohServer>): OkHttpClient {
    val bootstrap = servers.flatMap { it.bootstrap.entries }.associate { it.key to it.value }
    val hosts = servers.map { it.url.toHttpUrl().host }.toSet()
    return OkHttpClient.Builder()
        .dns { host ->
            if (host !in hosts) throw UnknownHostException("Not a DNS-over-HTTPS server: $host")
            bootstrap[host] ?: Dns.SYSTEM.lookup(host)
        }
        .followRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()
}

/**
 * Resolves a host through the system resolver and falls back to DNS-over-HTTPS (Quad9 and Cloudflare) when the
 * system lookup fails, returns only demoted or unroutable addresses, or a recent connect to the host failed.
 * Addresses are deduplicated and ordered by [AddressOrder] with the last working address first. TLS still checks
 * the real host name.
 */
class ResilientDns internal constructor(
    private val system: Dns,
    private val doh: DohResolver,
    private val hasIpv6: () -> Boolean = AddressOrder::deviceHasIpv6,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : Dns {
    constructor() : this(Dns.SYSTEM, DohResolver())

    private val working = ConcurrentHashMap<String, InetAddress>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val logged = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > MAX_LOGGED_ENTRIES
    }

    @Volatile private var ipv6 = false
    @Volatile private var ipv6CheckedAt = 0L

    override fun lookup(hostname: String): List<InetAddress> {
        var failure: UnknownHostException? = null
        val fromSystem = try {
            system.lookup(hostname)
        } catch (e: UnknownHostException) {
            failure = e
            emptyList()
        }
        val hasV6 = deviceHasIpv6()
        val fromDoh = if (fromSystem.isEmpty() || !hasUsableAddress(fromSystem, hasV6) || recentlyFailed(hostname)) {
            doh.lookup(hostname)
        } else {
            emptyList()
        }
        val all = (fromSystem + fromDoh).distinct().map { InetAddress.getByAddress(hostname, it.address) }
        if (all.isEmpty()) throw failure ?: UnknownHostException(hostname)
        val ordered = AddressOrder.order(all, hasV6, working[hostname])
        if (all.size > 1 || fromSystem.isEmpty()) {
            val list = ordered.joinToString(" ") { it.hostAddress.orEmpty() }
            if (firstSince("resolve $hostname ${all.mapNotNull { it.hostAddress }.sorted()}")) LauncherLog.d("net", "$hostname resolves to $list")
        }
        return ordered
    }

    private fun hasUsableAddress(addresses: List<InetAddress>, hasIpv6: Boolean): Boolean =
        addresses.any { addr ->
            !AddressOrder.isDemoted(addr) &&
                !addr.isAnyLocalAddress &&
                !addr.isMulticastAddress &&
                (addr is Inet4Address || (hasIpv6 && addr is Inet6Address))
        }

    /** True the first time [key] is seen in [LOG_REPEAT_MS], so a line that would repeat for every request is written once. */
    private fun firstSince(key: String): Boolean {
        val now = nowMillis()
        return synchronized(logged) {
            val at = logged[key]
            if (at == null || now - at > LOG_REPEAT_MS) {
                logged[key] = now
                true
            } else {
                false
            }
        }
    }

    private fun deviceHasIpv6(): Boolean {
        val now = nowMillis()
        if (now - ipv6CheckedAt > IPV6_CHECK_MS) {
            ipv6 = hasIpv6()
            ipv6CheckedAt = now
        }
        return ipv6
    }

    /** True for a short while after a connect to [host] failed, so calls to a host that is down give up on each address sooner. */
    fun recentlyFailed(host: String): Boolean = failedAt[host]?.let { nowMillis() - it < FAILED_MS } == true

    internal fun loggedCount(): Int = synchronized(logged) { logged.size }

    val eventListenerFactory = EventListener.Factory {
        object : EventListener() {
            override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                val address = inetSocketAddress.address ?: return
                val host = call.request().url.host
                failedAt.remove(host)
                if (working.put(host, address) != address) {
                    LauncherLog.i("net", "$host connected via ${address.hostAddress}")
                }
            }

            override fun connectFailed(
                call: Call,
                inetSocketAddress: InetSocketAddress,
                proxy: Proxy,
                protocol: Protocol?,
                ioe: IOException,
            ) {
                val address = inetSocketAddress.address ?: return
                val host = call.request().url.host
                failedAt[host] = nowMillis()
                working.remove(host, address)
                if (firstSince("fail $host ${address.hostAddress}")) {
                    LauncherLog.w("net", "$host ${address.hostAddress} did not connect (${ioe.javaClass.simpleName})")
                }
            }
        }
    }

    /** Gives up on an address after [FAST_CONNECT_MS] for a host whose connects just failed. */
    val fastFail = Interceptor { chain ->
        if (recentlyFailed(chain.request().url.host)) chain.withConnectTimeout(FAST_CONNECT_MS.toInt(), TimeUnit.MILLISECONDS).proceed(chain.request())
        else chain.proceed(chain.request())
    }

    private companion object {
        const val IPV6_CHECK_MS = 30_000L
        const val FAILED_MS = 120_000L
        const val FAST_CONNECT_MS = 1_500L
        const val LOG_REPEAT_MS = 300_000L
        const val MAX_LOGGED_ENTRIES = 256
    }
}
