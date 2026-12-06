package com.phonelauncher.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class BrowserFetcherTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @Before fun setUp() = server.startHttps()

    @After fun tearDown() = server.close()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(LoopbackDns())
        .sslSocketFactory(TestTls.client.sslSocketFactory(), TestTls.client.trustManager)
        .followSslRedirects(false)
        .build()

    private fun fetcher() = BrowserFetcher(client, Dispatchers.IO)
    private fun url(path: String) = "https://cdn.modrinth.com:${server.port}$path"

    @Test
    fun sendsTheWebViewsCookiesUserAgentAndReferer() = runTest {
        server.enqueue(MockResponse.Builder().body("jar bytes").build())
        val out = tmp.newFile("out.jar")
        val got = fetcher().fetch(BrowserRequest(url("/f/journeymap.jar"), "Mozilla/5.0 WebView", "cf=1; a=b", "https://www.curseforge.com/page"), out)

        val request = server.takeRequest()
        assertEquals("Mozilla/5.0 WebView", request.headers["User-Agent"])
        assertEquals("cf=1; a=b", request.headers["Cookie"])
        assertEquals("https://www.curseforge.com/page", request.headers["Referer"])
        assertEquals("jar bytes", out.readText())
        assertEquals(9L, got.bytes)
        assertTrue(got.offeredNames.contains("journeymap.jar"))
        assertFalse(java.io.File(out.path + ".part").exists())
    }

    @Test
    fun theServersFileNameIsOfferedFirst() = runTest {
        server.enqueue(
            MockResponse.Builder().body("x")
                .headers(Headers.headersOf("Content-Disposition", "attachment; filename=\"Real Name-1.0.jar\"")).build(),
        )
        val got = fetcher().fetch(BrowserRequest(url("/download?id=7"), null, null, null), tmp.newFile("o.jar"))
        assertEquals("Real Name-1.0.jar", got.offeredNames.first())
    }

    @Test
    fun anEncodedDispositionNameIsDecoded() {
        assertEquals("my mod.jar", BrowserFetcher.dispositionName("attachment; filename*=UTF-8''my%20mod.jar"))
        assertEquals("a.jar", BrowserFetcher.dispositionName("attachment; filename=a.jar"))
        assertEquals(null, BrowserFetcher.dispositionName("inline"))
    }

    @Test
    fun aPlainHttpAddressIsRefusedBeforeAnyRequest() = runTest {
        assertThrows(BrowserFetchException::class.java) {
            kotlinx.coroutines.runBlocking { fetcher().fetch(BrowserRequest("http://cdn.modrinth.com/a.jar", null, null, null), tmp.newFile("a.jar")) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aFileOverTheSizeLimitIsStoppedAndLeavesNothing() = runTest {
        server.enqueue(MockResponse.Builder().body("0123456789").build())
        val out = java.io.File(tmp.root, "big.jar")
        assertThrows(BrowserFetchException::class.java) {
            kotlinx.coroutines.runBlocking { fetcher().fetch(BrowserRequest(url("/big.jar"), null, null, null), out, maxBytes = 5) }
        }
        assertFalse(out.exists())
        assertFalse(java.io.File(out.path + ".part").exists())
    }

    @Test
    fun anErrorStatusIsAFailure() = runTest {
        server.enqueue(MockResponse.Builder().code(403).build())
        assertThrows(BrowserFetchException::class.java) {
            kotlinx.coroutines.runBlocking { fetcher().fetch(BrowserRequest(url("/f.jar"), null, null, null), tmp.newFile("f.jar")) }
        }
    }

    @Test
    fun theBrowserClientRefusesAddressesOnThePhoneAndItsNetwork() {
        val dns = PublicDns { listOf(InetAddress.getByName(it)) }
        listOf(
            "127.0.0.1", "10.0.0.5", "192.168.1.2", "169.254.1.1", "0.0.0.0", "0.1.2.3", "100.64.0.1", "100.127.255.254",
            "255.255.255.255", "fc00::1", "fd12:3456::1", "::1", "fe80::1",
        ).forEach { ip ->
            assertThrows(java.io.IOException::class.java) { dns.lookup(ip) }
        }
        assertEquals(1, dns.lookup("93.184.216.34").size)
        assertEquals(1, dns.lookup("100.128.0.1").size)
        assertEquals(1, dns.lookup("2606:4700::1111").size)
    }

    @Test
    fun theWebViewsCookiesStayWithThePagesHostAcrossRedirects() = runTest {
        server.enqueue(MockResponse.Builder().code(302).headers(Headers.headersOf("Location", url("/same"))).build())
        server.enqueue(MockResponse.Builder().code(302).headers(Headers.headersOf("Location", "https://github.com:${server.port}/other.jar")).build())
        server.enqueue(MockResponse.Builder().body("jar").build())
        fetcher().fetch(BrowserRequest(url("/start"), null, "session=secret", null), tmp.newFile("r.jar"))

        assertEquals("session=secret", server.takeRequest().headers["Cookie"])
        assertEquals("session=secret", server.takeRequest().headers["Cookie"])
        val last = server.takeRequest()
        assertEquals("github.com", last.url.host)
        assertEquals(null, last.headers["Cookie"])
    }

    @Test
    fun cancellingADownloadStopsAStalledRead() = runBlocking {
        server.enqueue(MockResponse.Builder().body("0123456789").throttleBody(1, 30, TimeUnit.SECONDS).build())
        val job = launch(Dispatchers.Default) {
            fetcher().fetch(BrowserRequest(url("/slow.jar"), null, null, null), tmp.newFile("slow.jar"))
        }
        server.takeRequest()
        delay(300)
        val started = System.nanoTime()
        job.cancelAndJoin()
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
    }
}
