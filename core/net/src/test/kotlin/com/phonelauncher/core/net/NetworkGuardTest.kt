package com.phonelauncher.core.net

import com.phonelauncher.core.model.BlockedHostException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Collections

class NetworkGuardTest {
    private val server = MockWebServer()

    @Before fun setUp() = server.startHttps()

    @After fun tearDown() = server.close()

    private fun url(host: String, path: String = "/", scheme: String = "https") = "$scheme://$host:${server.port}$path"

    private fun OkHttpClient.get(url: String) = newCall(Request.Builder().url(url).build()).execute()

    @Test
    fun hostOutsideAllowedListThrowsInDebug() {
        val log = BlockedHostLog()
        val e = assertThrows(BlockedHostException::class.java) { testClient(debug = true, log = log).get(url("example.com")) }
        assertEquals("example.com", e.host)
        assertEquals(0, server.requestCount)
        assertEquals(BlockedHost("example.com", BlockReason.HOST_NOT_ALLOWED, 0), log.recent().single().copy(atEpochMs = 0))
    }

    @Test
    fun iconClientReachesOnlyTheIconHosts() {
        server.enqueue(MockResponse.Builder().body("modrinth icon").build())
        testClient(icons = true).get(url("cdn.modrinth.com", "/data/AANobbMI/icon.png")).use { assertEquals("modrinth icon", it.body.string()) }

        val blocked = listOf("api.modrinth.com", "api.curseforge.com", "media.forgecdn.net", "piston-data.mojang.com", "github.com", "example.com")
        for (host in blocked) {
            assertThrows(host, BlockedHostException::class.java) { testClient(icons = true).get(url(host)) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun iconHostRedirectingElsewhereIsStopped() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("api.modrinth.com", "/v2/search")).build())
        assertThrows(BlockedHostException::class.java) { testClient(icons = true).get(url("cdn.modrinth.com", "/icon.png")) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun ipLiteralIsBlocked() {
        assertThrows(BlockedHostException::class.java) { testClient().get(url("127.0.0.1")) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun plainHttpToAllowedHostIsBlocked() {
        val log = BlockedHostLog()
        assertThrows(BlockedHostException::class.java) { testClient(log = log).get(url("api.modrinth.com", scheme = "http")) }
        assertEquals(BlockReason.NOT_HTTPS, log.recent().single().reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allowedHostPassesWithUserAgent() {
        server.enqueue(MockResponse.Builder().body("ok").build())
        testClient().get(url("api.modrinth.com", "/v2/search")).use { assertEquals("ok", it.body.string()) }
        val recorded = server.takeRequest()
        assertEquals("CrimsonLauncher/1.2.3 (https://github.com/Tapuuk/crimson-launcher)", recorded.headers["User-Agent"])
    }

    @Test
    fun redirectToBlockedHostNeverResolvesOrConnects() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val listener = object : EventListener() {
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                events += "dnsEnd:$domainName"
            }

            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                events += "connectStart"
            }

            override fun secureConnectStart(call: Call) {
                events += "secureConnectStart"
            }
        }
        val dns = LoopbackDns()
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("evil.example.org", "/x")).build())

        val e = assertThrows(BlockedHostException::class.java) { testClient(dns = dns, listener = listener).get(url("cdn.modrinth.com", "/a")) }

        assertEquals("evil.example.org", e.host)
        assertEquals(1, server.requestCount)
        assertEquals(listOf("cdn.modrinth.com"), dns.lookups)
        // OkHttp emits dnsStart just before it calls Dns.lookup, which is where the guard throws.
        assertEquals(listOf("dnsEnd:cdn.modrinth.com", "connectStart", "secureConnectStart"), events.toList())
    }

    @Test
    fun redirectToAllowedHostIsFollowed() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("cdn.modrinth.com", "/b")).build())
        server.enqueue(MockResponse.Builder().body("done").build())
        testClient().get(url("api.modrinth.com", "/a")).use { assertEquals("done", it.body.string()) }
    }

    @Test
    fun redirectFromHttpsToHttpIsNotFollowed() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("cdn.modrinth.com", "/b", scheme = "http")).build())
        testClient().get(url("api.modrinth.com", "/a")).use { assertEquals(302, it.code) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun releaseBlocksWithIoExceptionAndLogs() {
        val log = BlockedHostLog()
        val e = assertThrows(IOException::class.java) { testClient(debug = false, log = log).get(url("tracker.example.net", "/p?id=1")) }
        assertTrue(e is BlockedHostIOException)
        assertTrue(e.isBlockedHost())
        assertTrue(e.cause is BlockedHostException)
        assertEquals("tracker.example.net", log.recent().single().host)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun releaseRedirectToBlockedHostFailsAsIoException() {
        val dns = LoopbackDns()
        server.enqueue(MockResponse.Builder().code(301).addHeader("Location", url("evil.example.org")).build())
        val e = assertThrows(IOException::class.java) { testClient(debug = false, dns = dns).get(url("cdn.modrinth.com")) }
        assertTrue(e.isBlockedHost())
        assertFalse("evil.example.org" in dns.lookups)
    }

    @Test
    fun curseForgeHostsAreBlocked() {
        listOf("api.curseforge.com", "edge.forgecdn.net", "media.forgecdn.net").forEach { host ->
            assertThrows(host, BlockedHostException::class.java) { testClient().get(url(host)) }
        }
    }

    @Test
    fun skinTexturesAreAllowedAndNothingElseIs() {
        server.enqueue(MockResponse.Builder().body("png").build())
        testClient().get(url("textures.minecraft.net", "/texture/abc")).use { assertEquals("png", it.body.string()) }
        listOf("minecraft.net", "textures.minecraft.net.evil.example", "skins.example.com", "crafatar.com").forEach { host ->
            assertThrows(host, BlockedHostException::class.java) { testClient().get(url(host)) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun onlyTheSkinClientReachesMojangsProfileServer() {
        server.enqueue(MockResponse.Builder().body("profile").build())
        server.enqueue(MockResponse.Builder().body("lookup").build())
        testClient(skins = true).get(url("sessionserver.mojang.com", "/session/minecraft/profile/x")).use { assertEquals("profile", it.body.string()) }
        testClient(skins = true).get(url("api.minecraftservices.com", "/minecraft/profile/lookup/name/x")).use { assertEquals("lookup", it.body.string()) }
        assertThrows(BlockedHostException::class.java) { testClient().get(url("sessionserver.mojang.com")) }
        assertThrows(BlockedHostException::class.java) { testClient(skins = true).get(url("example.com")) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun updateClientReachesGitHubReleasesAndNothingElse() {
        server.enqueue(MockResponse.Builder().body("[]").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("release-assets.githubusercontent.com", "/asset")).build())
        server.enqueue(MockResponse.Builder().body("apk").build())
        testClient(updates = true).get(url("api.github.com", "/repos/o/r/releases")).use { assertEquals("[]", it.body.string()) }
        testClient(updates = true).get(url("github.com", "/o/r/releases/download/t/crimson-launcher-2.apk")).use { assertEquals("apk", it.body.string()) }
        listOf("api.modrinth.com", "piston-data.mojang.com", "api.mclo.gs", "raw.githubusercontent.com", "example.com").forEach { host ->
            assertThrows(host, BlockedHostException::class.java) { testClient(updates = true).get(url(host)) }
        }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun onlyTheUpdateClientReachesGitHubsApi() {
        assertThrows(BlockedHostException::class.java) { testClient().get(url("api.github.com", "/repos/o/r/releases")) }
        assertThrows(BlockedHostException::class.java) { testClient(skins = true).get(url("api.github.com")) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun blockedHostLogKeepsLastHundred() {
        val log = BlockedHostLog()
        repeat(150) { log.record("h$it.example", BlockReason.HOST_NOT_ALLOWED) }
        val hosts = log.recent().map { it.host }
        assertEquals(BlockedHostLog.CAPACITY, hosts.size)
        assertEquals("h50.example", hosts.first())
        assertEquals("h149.example", hosts.last())
    }
}
