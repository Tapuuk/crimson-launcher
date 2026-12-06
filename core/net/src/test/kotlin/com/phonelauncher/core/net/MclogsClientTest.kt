package com.phonelauncher.core.net

import com.phonelauncher.core.model.BlockedHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

class MclogsClientTest {
    private val server = MockWebServer()

    @Before fun setUp() = server.startHttps()

    @After fun tearDown() = server.close()

    private fun client(host: String = "api.mclo.gs") =
        MclogsClient(testClient(logUpload = true), Dispatchers.IO, "https://$host:${server.port}/1/log".toHttpUrl())

    @Test
    fun postsTheLogAsTheContentFieldAndReturnsTheLink() = runTest {
        server.enqueue(json("""{"success":true,"id":"abc123","url":"https://mclo.gs/abc123","raw":"https://api.mclo.gs/1/raw/abc123"}"""))
        val log = "[12:00:00] [main/INFO]: Loading Minecraft 1.20.1\nä & = + 😀"

        assertEquals("https://mclo.gs/abc123", client().upload(log))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/1/log", request.url.encodedPath)
        assertTrue(request.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        val body = request.body!!.utf8()
        assertTrue(body.startsWith("content="))
        assertEquals(log, URLDecoder.decode(body.removePrefix("content="), "UTF-8"))
    }

    @Test
    fun anErrorAnswerFailsWithMclogsReason() = runTest {
        server.enqueue(json("""{"success":false,"error":"Too many requests."}""", code = 429))
        val e = runCatching { client().upload("x") }.exceptionOrNull()
        assertEquals("Too many requests.", (e as LogUploadException).reason)
    }

    @Test
    fun anAnswerWithoutAnHttpsLinkFails() = runTest {
        server.enqueue(json("""{"success":true,"url":"javascript:alert(1)"}"""))
        assertTrue(runCatching { client().upload("x") }.exceptionOrNull() is LogUploadException)
        server.enqueue(MockResponse.Builder().code(502).body("<html>Bad gateway</html>").build())
        val e = runCatching { client().upload("x") }.exceptionOrNull()
        assertEquals("HTTP 502", (e as LogUploadException).reason)
    }

    @Test
    fun theUploadClientReachesOnlyMclogsAndNoOtherClientReachesIt() {
        for (host in listOf("api.modrinth.com", "cdn.modrinth.com", "piston-data.mojang.com", "mclo.gs", "example.com")) {
            assertThrows(host, BlockedHostException::class.java) {
                testClient(logUpload = true).newCall(Request.Builder().url("https://$host:${server.port}/").build()).execute()
            }
        }
        assertThrows(BlockedHostException::class.java) {
            testClient().newCall(Request.Builder().url("https://api.mclo.gs:${server.port}/1/log").build()).execute()
        }
        assertThrows(BlockedHostException::class.java) {
            testClient(icons = true).newCall(Request.Builder().url("https://api.mclo.gs:${server.port}/1/log").build()).execute()
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aLogWithinTheLimitsIsSentUnchanged() {
        val log = (1..100).joinToString("\n") { "line $it" }
        assertEquals(log, MclogsClient.fit(log, maxLines = 100, maxBytes = log.length))
    }

    @Test
    fun tooManyLinesKeepsTheStartAndTheEnd() {
        val log = (1..1000).joinToString("\n") { "line $it" }
        val out = MclogsClient.fit(log, maxLines = 101, maxBytes = 1_000_000).split('\n')
        assertEquals(101, out.size)
        assertEquals((1..50).map { "line $it" }, out.take(50))
        assertEquals("[... 900 lines left out to fit mclo.gs's size limit ...]", out[50])
        assertEquals((951..1000).map { "line $it" }, out.drop(51))
    }

    @Test
    fun tooManyBytesKeepsTheStartAndTheEndWithinTheLimit() {
        val log = (1..2000).joinToString("\n") { "é line $it ".repeat(10) }
        val max = 20_000
        val out = MclogsClient.fit(log, maxBytes = max)
        assertTrue(out.toByteArray(Charsets.UTF_8).size <= max)
        val lines = out.split('\n')
        val all = log.split('\n')
        val cut = lines.indexOfFirst { it.startsWith("[... ") }
        assertEquals(all.take(cut), lines.take(cut))
        assertEquals(all.takeLast(lines.size - cut - 1), lines.drop(cut + 1))
        assertEquals("[... ${all.size - lines.size + 1} lines left out to fit mclo.gs's size limit ...]", lines[cut])
        assertTrue(cut > 10 && lines.size - cut - 1 > 10)
    }

    @Test
    fun theRealLimitsHoldForAHugeLog() {
        val log = (1..60_000).joinToString("\n") { "[12:00:00] [Render thread/WARN]: Missing texture minecraft:block/x$it ".padEnd(220, '.') }
        val out = MclogsClient.fit(log)
        assertTrue(out.toByteArray().size <= MclogsClient.MAX_BYTES)
        assertTrue(out.split('\n').size <= MclogsClient.MAX_LINES)
        assertTrue(out.startsWith("[12:00:00] [Render thread/WARN]: Missing texture minecraft:block/x1 "))
        assertTrue(out.endsWith(log.substringAfterLast('\n')))
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
}
