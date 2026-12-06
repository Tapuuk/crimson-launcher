package com.phonelauncher.core.net

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.HashMismatchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.Collections
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class NetDeviceTest {
    private val server = MockWebServer()
    private val content = Random(7).nextBytes(300_000)
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "net-device-test")
    private val lookups = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        server.useHttps(serverCerts.sslSocketFactory())
        server.start(LOOPBACK, 0)
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @After
    fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private fun client(debug: Boolean = true, log: BlockedHostLog = BlockedHostLog(), listener: EventListener? = null): OkHttpClient =
        buildOkHttpClient(
            NetworkGuard(NetworkGuardConfig(debug = debug), log),
            UserAgentInterceptor(AppInfo("9.9")),
            Dns { host -> lookups += host; listOf(LOOPBACK) },
        ).newBuilder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .apply { if (listener != null) eventListener(listener) }
            .build()

    private fun downloader(debug: Boolean = true) = DownloaderImpl(client(debug), Dispatchers.IO, maxAttempts = 3, baseBackoffMs = 10)

    private fun url(host: String, path: String = "/f.jar", scheme: String = "https") = "$scheme://$host:${server.port}$path"

    private fun OkHttpClient.get(url: String) = newCall(Request.Builder().url(url).build()).execute()

    private fun ByteArray.sha1() = MessageDigest.getInstance("SHA-1").digest(this).joinToString("") { "%02x".format(it) }

    private fun writePart(dest: File, bytes: ByteArray, etag: String?) {
        dest.parentFile!!.mkdirs()
        File(dest.path + ".part").writeBytes(bytes)
        if (etag != null) File(dest.path + ".part.validator").writeText(etag)
    }

    private fun serveWithRanges() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                if (range == null || request.headers["If-Range"] != ETAG) {
                    return MockResponse.Builder().addHeader("ETag", ETAG).body(Buffer().write(content)).build()
                }
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                return MockResponse.Builder()
                    .code(206)
                    .addHeader("ETag", ETAG)
                    .addHeader("Content-Range", "bytes $start-${content.size - 1}/${content.size}")
                    .body(Buffer().write(content, start, content.size - start))
                    .build()
            }
        }
    }

    @Test
    fun blockedHostFailsInDebug() {
        val log = BlockedHostLog()
        val e = assertThrows(BlockedHostException::class.java) { client(log = log).get(url("example.com")) }
        assertEquals("example.com", e.host)
        assertEquals(0, server.requestCount)
        assertEquals("example.com", log.recent().single().host)
    }

    @Test
    fun blockedHostFailsAsIoExceptionInRelease() {
        val e = assertThrows(IOException::class.java) { client(debug = false).get(url("example.com")) }
        assertEquals("example.com", (e as BlockedHostIOException).host)
    }

    @Test
    fun plainHttpIsBlocked() {
        assertThrows(BlockedHostException::class.java) { client().get(url("api.modrinth.com", scheme = "http")) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun allowedHostPassesWithUserAgent() {
        server.enqueue(MockResponse.Builder().body("ok").build())
        client().get(url("api.modrinth.com", "/v2/project/x")).use { assertEquals("ok", it.body.string()) }
        assertEquals("CrimsonLauncher/9.9 (https://github.com/Tapuuk/crimson-launcher)", server.takeRequest().headers["User-Agent"])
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
        }
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url("evil.example.org")).build())
        assertThrows(BlockedHostException::class.java) { client(listener = listener).get(url("cdn.modrinth.com")) }
        assertEquals(1, server.requestCount)
        assertEquals(listOf("cdn.modrinth.com"), lookups.toList())
        assertEquals(listOf("dnsEnd:cdn.modrinth.com", "connectStart"), events.toList())
    }

    @Test
    fun resumesPartialFileWithIfRange() = runBlocking {
        serveWithRanges()
        val dest = File(dir, "a/f.jar")
        writePart(dest, content.copyOfRange(0, 123_456), ETAG)

        downloader().download(DownloadRequest(url("cdn.modrinth.com"), dest.path, sha1 = content.sha1(), sizeBytes = content.size.toLong()))

        assertArrayEquals(content, dest.readBytes())
        val recorded = server.takeRequest()
        assertEquals("bytes=123456-", recorded.headers["Range"])
        assertEquals(ETAG, recorded.headers["If-Range"])
    }

    @Test
    fun stalePartIsReplaced() = runBlocking {
        serveWithRanges()
        val dest = File(dir, "stale.jar")
        writePart(dest, Random(3).nextBytes(100_000), "\"older\"")

        downloader().download(DownloadRequest(url("cdn.modrinth.com"), dest.path, sha1 = content.sha1()))

        assertArrayEquals(content, dest.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun hashMismatchIsRejected() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(content)).build())
        val dest = File(dir, "bad.jar")
        assertThrows(HashMismatchException::class.java) {
            runBlocking { downloader().download(DownloadRequest(url("cdn.modrinth.com"), dest.path, sha1 = "0".repeat(40))) }
        }
        assertFalse(dest.exists())
        assertFalse(File(dest.path + ".part").exists())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun blockedHostDownloadFailsWithoutRequest() {
        assertThrows(BlockedHostException::class.java) {
            runBlocking { downloader().download(DownloadRequest(url("files.example.com"), File(dir, "x.jar").path)) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun skipsPresentFileAndCountsProgress() = runBlocking {
        serveWithRanges()
        File(dir, "0.bin").writeBytes(content)
        val requests = (0 until 4).map {
            DownloadRequest(url("cdn.modrinth.com", "/$it.bin"), File(dir, "$it.bin").path, sha1 = content.sha1(), sizeBytes = content.size.toLong())
        }
        val updates = downloader().downloadAll(requests, parallelism = 2).toList()
        val total = content.size.toLong() * 4
        assertEquals(DownloadProgress(4, 4, total, total, null), updates.last())
        assertEquals(3, server.requestCount)
        requests.forEach { assertArrayEquals(content, File(it.destPath).readBytes()) }
        assertNull(server.takeRequest().headers["Range"])
        assertTrue(File(dir, "1.bin").isFile)
    }

    private companion object {
        const val ETAG = "\"v1\""
        val LOOPBACK: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
        val cert: HeldCertificate = HeldCertificate.Builder()
            .commonName("phonelauncher-test")
            .addSubjectAlternativeName("api.modrinth.com")
            .addSubjectAlternativeName("cdn.modrinth.com")
            .build()
        val serverCerts: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts: HandshakeCertificates = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
    }
}
