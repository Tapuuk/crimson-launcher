package com.phonelauncher.core.net

import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.HashMismatchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class DownloaderImplTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val content = Random(42).nextBytes(200_000)
    private val downloader = DownloaderImpl(testClient(), Dispatchers.IO, maxAttempts = 3, baseBackoffMs = 10)

    @Before fun setUp() = server.startHttps()

    @After fun tearDown() = server.close()

    private fun url(path: String = "/file.jar", host: String = "cdn.modrinth.com") = "https://$host:${server.port}$path"

    private fun dest(name: String = "file.jar") = File(tmp.root, "sub/$name")

    private fun part(name: String = "file.jar") = File(dest(name).path + ".part")

    private fun validator(name: String = "file.jar") = File(dest(name).path + ".part.validator")

    private fun body(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes)).build()

    private fun writePart(bytes: ByteArray, etag: String?) {
        part().parentFile!!.mkdirs()
        part().writeBytes(bytes)
        if (etag != null) validator().writeText(etag)
    }

    /** Serves [content] with ETag [ETAG] and honours Range only when If-Range matches. */
    private fun serveWithRanges() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                if (range == null || request.headers["If-Range"] != ETAG) {
                    return MockResponse.Builder().addHeader("ETag", ETAG).body(Buffer().write(content)).build()
                }
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                if (start >= content.size) {
                    return MockResponse.Builder().code(416).addHeader("Content-Range", "bytes */${content.size}").build()
                }
                return MockResponse.Builder()
                    .code(206)
                    .addHeader("ETag", ETAG)
                    .addHeader("Content-Range", "bytes $start-${content.size - 1}/${content.size}")
                    .body(Buffer().write(content, start, content.size - start))
                    .build()
            }
        }
    }

    private fun sha1Request(size: Long? = content.size.toLong()) =
        DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), sizeBytes = size)

    @Test
    fun downloadsAndVerifiesSha1AndSha512() = runBlocking {
        server.enqueue(body(content))
        val file = downloader.download(
            DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), sha512 = content.hex("SHA-512"), sizeBytes = content.size.toLong()),
        )
        assertArrayEquals(content, file.readBytes())
        assertFalse(part().exists())
        assertFalse(validator().exists())
        assertEquals("identity", server.takeRequest().headers["Accept-Encoding"])
    }

    @Test
    fun aFileLongerThanItsListedSizeIsKeptWhenTheHashMatches() = runBlocking {
        server.enqueue(body(content))
        val file = downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), sizeBytes = content.size - 1L))
        assertArrayEquals(content, file.readBytes())
    }

    @Test
    fun aFileLongerThanItsListedSizeFailsWhenNothingVerifiesIt() = runBlocking {
        repeat(3) { server.enqueue(body(content)) }
        assertThrows(java.io.IOException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(), dest().path, sizeBytes = content.size - 1L)) }
        }
        assertFalse(dest().exists())
    }

    @Test
    fun aFileLongerThanItsListedSizeFailsWhenTheHashDoesNotMatch() = runBlocking {
        repeat(3) { server.enqueue(body(content)) }
        assertThrows(HashMismatchException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(), dest().path, sha1 = "0".repeat(40), sizeBytes = content.size - 1L)) }
        }
        assertFalse(dest().exists())
    }

    @Test
    fun aFullDiskIsReportedAsSuchAndNotRetried() = runBlocking {
        repeat(3) { server.enqueue(body(content)) }
        val smallDisk = DownloaderImpl(testClient(), Dispatchers.IO, maxAttempts = 3, baseBackoffMs = 10) { file, append ->
            object : java.io.OutputStream() {
                private val out = java.io.FileOutputStream(file, append)
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (file.length() + len > 4) throw java.io.IOException("write failed: ENOSPC (No space left on device)")
                    out.write(b, off, len)
                }
                override fun close() = out.close()
            }
        }
        val e = runCatching { smallDisk.download(sha1Request()) }.exceptionOrNull()
        assertTrue(e.toString(), e is com.phonelauncher.core.model.NoSpaceLeftException)
        assertEquals(1, server.requestCount)
        assertFalse(dest().exists())
        assertFalse("the partial file doesn't keep the space", part().exists())
    }

    @Test
    fun hashMismatchIsRejectedAndNotRetried() = runBlocking {
        server.enqueue(body(content))
        server.enqueue(body(content))
        val wrong = "0".repeat(40)
        val e = assertThrows(HashMismatchException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(), dest().path, sha1 = wrong)) }
        }
        assertEquals(wrong, e.expected)
        assertEquals(content.hex("SHA-1"), e.actual)
        assertFalse(dest().exists())
        assertFalse(part().exists())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun sha512MismatchIsRejected() = runBlocking {
        server.enqueue(body(content))
        assertThrows(HashMismatchException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(), dest().path, sha512 = "ab".repeat(64))) }
        }
        assertFalse(dest().exists())
    }

    @Test
    fun resumesFromPartialFileWithIfRange() = runBlocking {
        serveWithRanges()
        writePart(content.copyOfRange(0, 75_000), ETAG)

        val file = downloader.download(sha1Request())

        assertArrayEquals(content, file.readBytes())
        val recorded = server.takeRequest()
        assertEquals("bytes=75000-", recorded.headers["Range"])
        assertEquals(ETAG, recorded.headers["If-Range"])
        assertEquals(1, server.requestCount)
        assertFalse(validator().exists())
    }

    @Test
    fun stalePartIsReplacedWhenValidatorChanged() = runBlocking {
        serveWithRanges()
        writePart(Random(1).nextBytes(75_000), "\"old-version\"")

        val file = downloader.download(sha1Request())

        assertArrayEquals(content, file.readBytes())
        assertEquals("\"old-version\"", server.takeRequest().headers["If-Range"])
        assertEquals(1, server.requestCount)
    }

    @Test
    fun partWithoutValidatorStartsOver() = runBlocking {
        serveWithRanges()
        writePart(content.copyOfRange(0, 75_000), etag = null)

        downloader.download(sha1Request())

        assertNull(server.takeRequest().headers["Range"])
        assertArrayEquals(content, dest().readBytes())
    }

    @Test
    fun resumedHashFailureRetriesOnceFromZero() = runBlocking {
        serveWithRanges()
        writePart(Random(2).nextBytes(75_000), ETAG)

        val file = downloader.download(sha1Request())

        assertArrayEquals(content, file.readBytes())
        assertEquals("bytes=75000-", server.takeRequest().headers["Range"])
        assertNull(server.takeRequest().headers["Range"])
        assertEquals(2, server.requestCount)
    }

    @Test
    fun completePartAnswered416GoesStraightToVerify() = runBlocking {
        serveWithRanges()
        writePart(content, ETAG)

        val file = downloader.download(sha1Request(size = null))

        assertArrayEquals(content, file.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun restartsWhenServerIgnoresRange() = runBlocking {
        server.enqueue(body(content))
        writePart(ByteArray(1000) { 7 }, ETAG)

        val file = downloader.download(sha1Request(size = null))

        assertArrayEquals(content, file.readBytes())
    }

    @Test
    fun skipsFilePresentWithRightHash() = runBlocking {
        dest().parentFile!!.mkdirs()
        dest().writeBytes(content)
        val file = downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1")))
        assertEquals(dest(), file)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun skipsFilePresentWithRightSizeWhenNoHash() = runBlocking {
        dest().parentFile!!.mkdirs()
        dest().writeBytes(content)
        downloader.download(DownloadRequest(url(), dest().path, sizeBytes = content.size.toLong()))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun redownloadsPresentFileWithNoHashOrSize() = runBlocking {
        server.enqueue(body(content))
        dest().parentFile!!.mkdirs()
        dest().writeBytes(byteArrayOf(1, 2, 3))
        downloader.download(DownloadRequest(url(), dest().path))
        assertArrayEquals(content, dest().readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun replacesFilePresentWithWrongHash() = runBlocking {
        server.enqueue(body(content))
        dest().parentFile!!.mkdirs()
        dest().writeBytes(byteArrayOf(1, 2, 3))
        val file = downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1")))
        assertArrayEquals(content, file.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aConnectionThatDropsMidFileResumesWhereItStopped() = runBlocking {
        val ranged = serveWithRanges().let { server.dispatcher!! }
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls++
                if (calls > 1) return ranged.dispatch(request)
                return MockResponse.Builder().addHeader("ETag", ETAG).body(Buffer().write(content)).onResponseBody(SocketEffect.CloseSocket()).build()
            }
        }

        val file = downloader.download(sha1Request())

        assertArrayEquals(content, file.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aConnectionThatKeepsDroppingFailsWithoutAFileInPlace() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().body(Buffer().write(content)).onResponseBody(SocketEffect.CloseSocket()).build()
        }

        val error = runCatching { downloader.download(sha1Request()) }.exceptionOrNull()

        assertTrue("$error", error is java.io.IOException && error !is HashMismatchException)
        assertFalse(dest().exists())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun retriesServerErrors() = runBlocking {
        server.enqueue(MockResponse.Builder().code(500).build())
        server.enqueue(body(content))
        val file = downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1")))
        assertArrayEquals(content, file.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun honoursRetryAfter() = runBlocking {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "1").build())
        server.enqueue(body(content))
        val started = System.nanoTime()
        downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1")))
        val waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("waited $waitedMs ms", waitedMs >= 900)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun doesNotRetryNotFound() = runBlocking {
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(body(content))
        val e = assertThrows(HttpStatusException::class.java) { runBlocking { downloader.download(DownloadRequest(url(), dest().path)) } }
        assertEquals(404, e.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun blockedHostFailsWithoutRetry() = runBlocking {
        assertThrows(BlockedHostException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(host = "files.example.com"), dest().path)) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun blockedHostInReleaseIsNotRetried() = runBlocking {
        val release = DownloaderImpl(testClient(debug = false), Dispatchers.IO, maxAttempts = 3, baseBackoffMs = 10)
        val e = assertThrows(BlockedHostIOException::class.java) {
            runBlocking { release.download(DownloadRequest(url(host = "files.example.com"), dest().path)) }
        }
        assertEquals("files.example.com", e.host)
    }

    @Test
    fun downloadAllReportsProgressCounts() = runBlocking {
        serveWithRanges()
        val skipped = dest("0.bin").apply { parentFile!!.mkdirs(); writeBytes(content) }
        val requests = (0 until 6).map {
            DownloadRequest(url("/$it.bin"), dest("$it.bin").path, sha1 = content.hex("SHA-1"), sizeBytes = content.size.toLong())
        }

        val updates = downloader.downloadAll(requests, parallelism = 3).toList()

        val total = content.size.toLong() * requests.size
        assertEquals(DownloadProgress(0, 6, 0, total, null), updates.first())
        assertEquals(DownloadProgress(6, 6, total, total, null), updates.last())
        assertTrue(updates.zipWithNext().all { (a, b) -> b.doneFiles >= a.doneFiles })
        assertEquals(5, server.requestCount)
        requests.forEach { assertArrayEquals(content, File(it.destPath).readBytes()) }
        assertTrue(skipped.exists())
    }

    @Test
    fun downloadAllWithUnknownSizesHasNullTotal() = runBlocking {
        serveWithRanges()
        val requests = (0 until 3).map { DownloadRequest(url("/$it.bin"), dest("$it.bin").path) }
        val last = downloader.downloadAll(requests).toList().last()
        assertEquals(3, last.doneFiles)
        assertNull(last.totalBytes)
        assertEquals(content.size.toLong() * 3, last.doneBytes)
    }

    @Test
    fun cancellationLeavesNoFileAtDestination() = runBlocking {
        server.enqueue(
            MockResponse.Builder().addHeader("ETag", ETAG).body(Buffer().write(content))
                .throttleBody(4096, 50, TimeUnit.MILLISECONDS).build(),
        )
        val job = launch(Dispatchers.Default) { downloader.download(DownloadRequest(url(), dest().path)) }
        delay(400)
        job.cancelAndJoin()
        assertFalse(dest().exists())
        assertTrue(part().exists() && part().length() in 1 until content.size)
        assertEquals(ETAG, validator().readText())
    }


    private fun blackholed(vararg hosts: String): DownloaderImpl {
        val rules = File.createTempFile("blackhole", ".txt").apply { deleteOnExit(); writeText(hosts.joinToString("\n") { "host $it" }) }
        return DownloaderImpl(testClient(blackhole = DebugBlackhole(rules, hangMillis = 5)), Dispatchers.IO, maxAttempts = 4, baseBackoffMs = 10)
    }

    @Test
    fun aMirrorServesTheFileWhenThePrimaryHostCannotBeConnectedTo() = runBlocking {
        server.enqueue(body(content))
        val file = blackholed("cdn.modrinth.com").download(
            DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), mirrors = listOf(url(host = "api.modrinth.com"))),
        )
        assertArrayEquals(content, file.readBytes())
        assertEquals(1, server.requestCount)
        assertEquals("api.modrinth.com", server.takeRequest().url.host)
    }

    @Test
    fun theMirrorIsNotTouchedWhenThePrimaryAnswers() = runBlocking {
        server.enqueue(body(content))
        downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), mirrors = listOf(url(host = "api.modrinth.com"))))
        assertEquals("cdn.modrinth.com", server.takeRequest().url.host)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aMissingFileOnThePrimaryIsNotLookedForOnAMirror() {
        server.enqueue(MockResponse.Builder().code(404).build())
        assertThrows(HttpStatusException::class.java) {
            runBlocking { downloader.download(DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), mirrors = listOf(url(host = "api.modrinth.com")))) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aMirrorFileThatFailsTheHashIsRefusedAndTheNextMirrorIsTried() = runBlocking {
        server.enqueue(body(content.copyOf().also { it[0] = (it[0] + 1).toByte() }))
        server.enqueue(body(content))
        val file = blackholed("cdn.modrinth.com").download(
            DownloadRequest(
                url(), dest().path, sha1 = content.hex("SHA-1"),
                mirrors = listOf(url(host = "api.modrinth.com"), url("/other.jar", host = "api.modrinth.com")),
            ),
        )
        assertArrayEquals(content, file.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun whenNoMirrorAnswersEitherTheFailureNamesThePrimaryHost() {
        val e = assertThrows(com.phonelauncher.core.model.HostUnreachableException::class.java) {
            runBlocking {
                blackholed("cdn.modrinth.com", "api.modrinth.com").download(
                    DownloadRequest(url(), dest().path, sha1 = content.hex("SHA-1"), mirrors = listOf(url(host = "api.modrinth.com"))),
                )
            }
        }
        assertEquals("cdn.modrinth.com", e.host)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aMirrorJarWithoutAHashMustAtLeastBeAJar() {
        server.enqueue(body(content))
        val e = assertThrows(CorruptArchiveException::class.java) {
            runBlocking { blackholed("cdn.modrinth.com").download(DownloadRequest(url(), dest().path, mirrors = listOf(url(host = "api.modrinth.com")))) }
        }
        assertTrue(e.message.orEmpty().contains("not a valid jar"))
        assertTrue("suppressed=${e.suppressed.toList()}", e.suppressed.any { it is com.phonelauncher.core.model.HostUnreachableException })
        assertEquals(1, server.requestCount)
        assertFalse(dest().exists())
    }

    @Test
    fun aCorruptMirrorJarFallsBackToTheNextMirrorWithoutRetrying() = runBlocking {
        val validJar = java.io.ByteArrayOutputStream().use { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("META-INF/MANIFEST.MF"))
                zip.write("Manifest-Version: 1.0\n".toByteArray())
                zip.closeEntry()
            }
            bytes.toByteArray()
        }
        server.enqueue(body(content))
        server.enqueue(body(validJar))
        val file = blackholed("cdn.modrinth.com").download(
            DownloadRequest(
                url(), dest().path,
                mirrors = listOf(url(host = "api.modrinth.com"), url("/good.jar", host = "api.modrinth.com")),
            ),
        )
        assertArrayEquals(validJar, file.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aUnreachableHostWithoutMirrorsIsTriedTwiceNotFourTimes() {
        val rules = File.createTempFile("blackhole", ".txt").apply { deleteOnExit(); writeText("all\n") }
        val counting = DebugBlackhole(rules, hangMillis = 1)
        val slow = DownloaderImpl(testClient(blackhole = counting), Dispatchers.IO, maxAttempts = 4, baseBackoffMs = 1)
        val e = assertThrows(com.phonelauncher.core.model.HostUnreachableException::class.java) {
            runBlocking { slow.download(DownloadRequest(url(), dest().path)) }
        }
        assertEquals(com.phonelauncher.core.model.FailureKind.TIMEOUT, e.kind)
    }

    private companion object {
        const val ETAG = "\"v1\""
    }
}
