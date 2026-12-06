package com.phonelauncher.core.net

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private fun ip(a: Int, b: Int, c: Int, d: Int) = inet(a, b, c, d)

private class FakeDoh(var answers: Map<String, List<InetAddress>> = emptyMap()) : DohResolver(emptyList(), OkHttpClient()) {
    val asked = mutableListOf<String>()

    override fun lookup(host: String): List<InetAddress> {
        asked += host
        return answers[host].orEmpty()
    }
}

private class FakeSystem(var answers: Map<String, List<InetAddress>>) : Dns {
    override fun lookup(hostname: String) = answers[hostname] ?: throw UnknownHostException(hostname)
}

class ResilientDnsTest {
    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    private fun server(): MockWebServer = MockWebServer().also { it.start(); servers += it }

    private fun dnsResponse(vararg addr: ByteArray, ttl: Long = 300): Buffer {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8); out.write(v and 0xFF) }
        u16(0); u16(0x8180); u16(1); u16(addr.size); u16(0); u16(0)
        "meta.fabricmc.net".split('.').forEach { out.write(it.length); out.write(it.toByteArray()) }
        out.write(0); u16(1); u16(1)
        for (a in addr) { out.write(0xC0); out.write(12); u16(1); u16(1); u16((ttl shr 16).toInt()); u16((ttl and 0xFFFF).toInt()); u16(4); out.write(a) }
        return Buffer().write(out.toByteArray())
    }

    private fun dohServer(s: MockWebServer) = DohServer(s.url("/dns-query").toString(), emptyMap())

    private fun dns(system: Map<String, List<InetAddress>>, doh: FakeDoh = FakeDoh(), ipv6: Boolean = false) =
        ResilientDns(FakeSystem(system), doh, hasIpv6 = { ipv6 })

    private fun ResilientDns.ips(host: String) = lookup(host).map { it.hostAddress }

    private fun v6(last: Int) = InetAddress.getByAddress(ByteArray(16).also { it[0] = 0x26; it[1] = 0x06; it[15] = last.toByte() })

    @Test
    fun addressesFromTheSystemAndDohAreJoinedWithoutRepeatsWhenFallbackIsNeeded() {
        val doh = FakeDoh(mapOf("meta.fabricmc.net" to listOf(ip(104, 21, 33, 240), ip(172, 67, 151, 177))))
        val resolver = dns(mapOf("meta.fabricmc.net" to listOf(ip(104, 21, 33, 241), ip(104, 21, 33, 240))), doh)
        val call = OkHttpClient().newCall(Request.Builder().url("https://meta.fabricmc.net/").build())
        resolver.eventListenerFactory.create(call).connectFailed(
            call,
            InetSocketAddress(ip(104, 21, 33, 241), 443),
            Proxy.NO_PROXY,
            null,
            java.io.IOException("timeout"),
        )
        val result = resolver.ips("meta.fabricmc.net")
        assertEquals(listOf("104.21.33.241", "104.21.33.240", "172.67.151.177"), result)
    }

    @Test
    fun addressesInTheBlockedCloudflareRangeComeAfterTheOthers() {
        val system = mapOf("maven.fabricmc.net" to listOf(ip(188, 114, 96, 5), ip(188, 114, 97, 5)))
        val doh = FakeDoh(mapOf("maven.fabricmc.net" to listOf(ip(104, 21, 33, 240), ip(172, 67, 151, 177))))
        assertEquals(
            listOf("104.21.33.240", "172.67.151.177", "188.114.96.5", "188.114.97.5"),
            dns(system, doh).ips("maven.fabricmc.net"),
        )
    }

    @Test
    fun theRangeEndsAtTheSecondOf188114RangeBlocks() {
        assertTrue(AddressOrder.isDemoted(ip(188, 114, 96, 0)))
        assertTrue(AddressOrder.isDemoted(ip(188, 114, 97, 255)))
        assertFalse(AddressOrder.isDemoted(ip(188, 114, 98, 1)))
        assertFalse(AddressOrder.isDemoted(ip(188, 114, 95, 255)))
    }

    @Test
    fun ipv6ComesFirstOnlyWhenThePhoneHasIt() {
        val system = mapOf("a.example" to listOf(ip(1, 1, 1, 1), v6(7), ip(188, 114, 96, 5)))
        assertEquals(listOf("2606:0:0:0:0:0:0:7", "1.1.1.1", "188.114.96.5"), dns(system, ipv6 = true).ips("a.example"))
        assertEquals(listOf("1.1.1.1", "188.114.96.5", "2606:0:0:0:0:0:0:7"), dns(system, ipv6 = false).ips("a.example"))
    }

    @Test
    fun theAddressThatConnectedLastGoesFirstAndIsForgottenWhenItFails() {
        val system = mapOf("a.example" to listOf(ip(1, 1, 1, 1), ip(2, 2, 2, 2), ip(3, 3, 3, 3)))
        val dns = dns(system)
        val call = OkHttpClient().newCall(Request.Builder().url("https://a.example/").build())
        val listener = dns.eventListenerFactory.create(call)
        listener.connectEnd(call, InetSocketAddress(ip(3, 3, 3, 3), 443), Proxy.NO_PROXY, null)
        assertEquals(listOf("3.3.3.3", "1.1.1.1", "2.2.2.2"), dns.ips("a.example"))
        listener.connectFailed(call, InetSocketAddress(ip(3, 3, 3, 3), 443), Proxy.NO_PROXY, null, java.io.IOException("timeout"))
        assertEquals(listOf("1.1.1.1", "2.2.2.2", "3.3.3.3"), dns.ips("a.example"))
        assertTrue(dns.recentlyFailed("a.example"))
    }

    @Test
    fun aHostTheSystemCannotResolveIsAnsweredByDoh() {
        assertEquals(listOf("1.2.3.4"), dns(emptyMap(), FakeDoh(mapOf("a.example" to listOf(ip(1, 2, 3, 4))))).ips("a.example"))
    }

    @Test
    fun aHostNeitherCanResolveStillFailsAsUnknown() {
        try {
            dns(emptyMap()).lookup("nope.example")
            fail("expected UnknownHostException")
        } catch (_: UnknownHostException) {
        }
    }

    @Test
    fun dohAddsNothingWhenItCannotAnswer() {
        assertEquals(listOf("1.1.1.1"), dns(mapOf("a.example" to listOf(ip(1, 1, 1, 1)))).ips("a.example"))
    }

    @Test
    fun dohIsSkippedWhenSystemReturnsUsableAddresses() {
        val doh = FakeDoh(mapOf("a.example" to listOf(ip(2, 2, 2, 2))))
        val dns = dns(mapOf("a.example" to listOf(ip(1, 1, 1, 1))), doh)
        assertEquals(listOf("1.1.1.1"), dns.ips("a.example"))
        assertTrue(doh.asked.isEmpty())

        val call = OkHttpClient().newCall(Request.Builder().url("https://a.example/").build())
        dns.eventListenerFactory.create(call).connectEnd(call, InetSocketAddress(ip(1, 1, 1, 1), 443), Proxy.NO_PROXY, null)
        assertEquals(listOf("1.1.1.1"), dns.ips("a.example"))
        assertTrue(doh.asked.isEmpty())
    }

    @Test
    fun dohIsAskedAfterConnectFailure() {
        val doh = FakeDoh(mapOf("a.example" to listOf(ip(2, 2, 2, 2))))
        val dns = dns(mapOf("a.example" to listOf(ip(1, 1, 1, 1))), doh)
        val call = OkHttpClient().newCall(Request.Builder().url("https://a.example/").build())
        dns.eventListenerFactory.create(call).connectFailed(call, InetSocketAddress(ip(1, 1, 1, 1), 443), Proxy.NO_PROXY, null, java.io.IOException("timeout"))
        assertEquals(listOf("1.1.1.1", "2.2.2.2"), dns.ips("a.example"))
        assertEquals(listOf("a.example"), doh.asked)
    }

    @Test
    fun dohIsAskedWhenSystemReturnsOnlyIpv6OnIpv4Device() {
        val doh = FakeDoh(mapOf("a.example" to listOf(ip(2, 2, 2, 2))))
        val dns = dns(mapOf("a.example" to listOf(v6(7))), doh, ipv6 = false)
        assertEquals(listOf("2.2.2.2", "2606:0:0:0:0:0:0:7"), dns.ips("a.example"))
        assertEquals(listOf("a.example"), doh.asked)
    }

    @Test
    fun addressesCarryTheirHostName() {
        assertEquals("a.example", dns(mapOf("a.example" to listOf(ip(1, 1, 1, 1)))).lookup("a.example").single().hostName)
    }

    @Test
    fun aBlockedAddressIsSkippedAndTheNextOneConnects() {
        val web = server().also { it.startHttps(); it.enqueue(MockResponse.Builder().body("ok").build()) }
        val rules = java.io.File.createTempFile("blackhole", ".txt").apply { deleteOnExit(); writeText("ip 188.114.96.0/23\n") }
        val blocked = InetAddress.getByAddress("api.modrinth.com", byteArrayOf(188.toByte(), 114, 96, 5))
        val dns = ResilientDns(FakeSystem(mapOf("api.modrinth.com" to listOf(blocked))), FakeDoh(mapOf("api.modrinth.com" to listOf(InetAddress.getLoopbackAddress()))), hasIpv6 = { false })
        val client = buildOkHttpClient(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), UserAgentInterceptor(AppInfo("1")), dns, DebugBlackhole(rules, hangMillis = 10))
            .newBuilder().sslSocketFactory(TestTls.client.sslSocketFactory(), TestTls.client.trustManager).build()
        val url = web.url("/").newBuilder().host("api.modrinth.com").build()
        client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals("ok", it.body.string()) }
        assertEquals(listOf("127.0.0.1", "188.114.96.5"), dns.lookup("api.modrinth.com").map { it.hostAddress })
    }

    @Test
    fun whenEveryAddressIsBlockedTheCallFailsAsUnreachable() {
        val rules = java.io.File.createTempFile("blackhole", ".txt").apply { deleteOnExit(); writeText("host api.modrinth.com\n") }
        val dns = ResilientDns(FakeSystem(mapOf("api.modrinth.com" to listOf(ip(188, 114, 96, 5), ip(188, 114, 97, 5)))), FakeDoh(), hasIpv6 = { false })
        val client = buildOkHttpClient(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), UserAgentInterceptor(AppInfo("1")), dns, DebugBlackhole(rules, hangMillis = 10))
        val e = try {
            client.newCall(Request.Builder().url("https://api.modrinth.com/").build()).execute().close()
            null
        } catch (e: java.io.IOException) {
            e
        }
        val unreachable = e!!.asUnreachable("api.modrinth.com")
        assertEquals(com.phonelauncher.core.model.FailureKind.TIMEOUT, (unreachable as com.phonelauncher.core.model.HostUnreachableException).kind)
    }

    @Test
    fun dohResolverAsksForAAndAaaaAndCachesTheAnswer() {
        val s = server()
        s.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                val query = Base64.getUrlDecoder().decode(request.url.queryParameter("dns"))
                return if (query.contentEquals(DnsMessage.encodeQuery("meta.fabricmc.net"))) {
                    MockResponse.Builder().body(dnsResponse(byteArrayOf(172.toByte(), 67, 151.toByte(), 177.toByte()))).build()
                } else {
                    MockResponse.Builder().code(500).build()
                }
            }
        }
        val resolver = DohResolver(listOf(dohServer(s)), OkHttpClient())
        assertEquals(listOf("172.67.151.177"), resolver.lookup("meta.fabricmc.net").map { it.hostAddress })
        assertEquals(listOf("172.67.151.177"), resolver.lookup("meta.fabricmc.net").map { it.hostAddress })
        assertEquals(2, s.requestCount)
        val req = s.takeRequest()
        assertEquals("application/dns-message", req.headers["Accept"])
    }

    @Test
    fun dohResolverJoinsTheAnswersOfEveryServer() {
        fun only(a: ByteArray) = server().also { s ->
            s.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    val query = Base64.getUrlDecoder().decode(request.url.queryParameter("dns"))
                    return if (query.contentEquals(DnsMessage.encodeQuery("meta.fabricmc.net"))) MockResponse.Builder().body(dnsResponse(a)).build() else MockResponse.Builder().code(500).build()
                }
            }
        }
        val first = only(byteArrayOf(104, 21, 33, 240.toByte()))
        val broken = server().also { it.dispatcher = object : mockwebserver3.Dispatcher() { override fun dispatch(request: mockwebserver3.RecordedRequest) = MockResponse.Builder().code(500).build() } }
        val second = only(byteArrayOf(172.toByte(), 67, 151.toByte(), 177.toByte()))
        val resolver = DohResolver(listOf(dohServer(first), dohServer(broken), dohServer(second)), OkHttpClient())
        assertEquals(listOf("104.21.33.240", "172.67.151.177"), resolver.lookup("meta.fabricmc.net").map { it.hostAddress })
    }

    @Test
    fun aFailedDohLookupIsRememberedForAMinute() {
        val s = server().also { it.dispatcher = object : mockwebserver3.Dispatcher() { override fun dispatch(request: mockwebserver3.RecordedRequest) = MockResponse.Builder().code(503).build() } }
        var now = 1_000_000L
        val resolver = DohResolver(listOf(dohServer(s)), OkHttpClient(), nowMillis = { now })
        assertTrue(resolver.lookup("meta.fabricmc.net").isEmpty())
        assertTrue(resolver.lookup("meta.fabricmc.net").isEmpty())
        assertEquals(2, s.requestCount)
        now += 61_000
        s.dispatcher = object : mockwebserver3.Dispatcher() { override fun dispatch(request: mockwebserver3.RecordedRequest) = MockResponse.Builder().body(dnsResponse(byteArrayOf(1, 2, 3, 4))).build() }
        assertEquals(listOf("1.2.3.4"), resolver.lookup("meta.fabricmc.net").map { it.hostAddress })
    }

    @Test
    fun dohClientRefusesAnyHostButItsServers() {
        val client = dohClient(DEFAULT_DOH_SERVERS)
        try {
            client.newCall(Request.Builder().url("https://example.com/").build()).execute()
            fail("expected UnknownHostException")
        } catch (_: UnknownHostException) {
        }
    }

    @Test
    fun theClientReachesAHostThroughTheDohAddressAfterTheSystemOneFails() {
        val web = server().also { it.startHttps(); it.enqueue(MockResponse.Builder().body("ok").build()) }
        val dead = InetAddress.getByAddress("api.modrinth.com", byteArrayOf(192.toByte(), 0, 2, 1))
        val doh = FakeDoh(mapOf("api.modrinth.com" to listOf(InetAddress.getLoopbackAddress())))
        val dns = ResilientDns(FakeSystem(mapOf("api.modrinth.com" to listOf(dead))), doh, hasIpv6 = { false })
        val client = buildOkHttpClient(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), UserAgentInterceptor(AppInfo("1")), dns)
            .newBuilder()
            .connectTimeout(50, TimeUnit.MILLISECONDS)
            .sslSocketFactory(TestTls.client.sslSocketFactory(), TestTls.client.trustManager)
            .build()
        val url = web.url("/").newBuilder().host("api.modrinth.com").build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().close()
            fail("expected connect failure to dead address")
        } catch (_: java.io.IOException) {
        }
        assertTrue(dns.recentlyFailed("api.modrinth.com"))
        client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals("ok", it.body.string()) }
    }

    @Test
    fun dohResolverRejectsOversizedResponses() {
        val s = server().also {
            it.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) =
                    MockResponse.Builder().body(Buffer().write(ByteArray(DohResolver.MAX_DOH_RESPONSE_BYTES + 1))).build()
            }
        }
        val resolver = DohResolver(listOf(dohServer(s)), OkHttpClient())
        assertTrue(resolver.lookup("meta.fabricmc.net").isEmpty())
    }

    @Test
    fun dohResolverRestoresInterruptFlagWhenInterrupted() {
        val s = server().also {
            it.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) =
                    MockResponse.Builder().bodyDelay(5, TimeUnit.SECONDS).body(dnsResponse(byteArrayOf(1, 2, 3, 4))).build()
            }
        }
        val resolver = DohResolver(listOf(dohServer(s)), OkHttpClient())
        val wasInterrupted = AtomicBoolean(false)
        val worker = Thread {
            resolver.lookup("meta.fabricmc.net")
            wasInterrupted.set(Thread.currentThread().isInterrupted)
            Thread.interrupted()
        }
        worker.start()
        Thread.sleep(50)
        worker.interrupt()
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertTrue(wasInterrupted.get())
    }

    @Test
    fun loggedEntriesAreBounded() {
        val dns = dns(emptyMap())
        val listener = dns.eventListenerFactory.create(OkHttpClient().newCall(Request.Builder().url("https://a.example/").build()))
        repeat(400) { i ->
            val call = OkHttpClient().newCall(Request.Builder().url("https://host$i.example/").build())
            listener.connectFailed(call, InetSocketAddress(ip(1, 1, 1, i and 0xFF), 443), Proxy.NO_PROXY, null, java.io.IOException("timeout"))
        }
        assertTrue(dns.loggedCount() <= 256)
    }
}
