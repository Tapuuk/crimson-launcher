package com.phonelauncher.engine

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.NoMatchingRuntimeException
import com.phonelauncher.core.model.RuntimeInUseException
import com.phonelauncher.engine.runtime.RuntimeArchive
import com.phonelauncher.engine.runtime.RuntimeManager
import com.phonelauncher.engine.runtime.RuntimePins
import com.phonelauncher.engine.runtime.TarReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class RuntimeSelectionTest {
    private val all = listOf(8, 17, 21, 25)

    @Test
    fun picksTheSmallestShippedRuntimeAtLeastTheRequiredOne() {
        assertEquals(8, RuntimePins.select(8, all))
        assertEquals(8, RuntimePins.select(6, all))
        assertEquals(17, RuntimePins.select(16, all))
        assertEquals(17, RuntimePins.select(17, all))
        assertEquals(21, RuntimePins.select(18, all))
        assertEquals(21, RuntimePins.select(21, all))
        assertEquals(25, RuntimePins.select(22, all))
        assertEquals(25, RuntimePins.select(25, all))
    }

    @Test
    fun throwsWithTheAvailableListWhenNothingFits() {
        try {
            RuntimePins.select(26, all)
            fail("expected NoMatchingRuntimeException")
        } catch (e: NoMatchingRuntimeException) {
            assertEquals(26, e.requiredMajor)
            assertEquals(all, e.available)
            assertTrue(e.message!!.contains("Java 26"))
        }
    }

    @Test
    fun pinsCoverEveryMajorForArm64WithFullHashes() {
        val pins = RuntimePins.forAbi(Abi.ARM64_V8A)
        assertEquals(all, pins.map { it.major })
        pins.forEach {
            assertTrue(it.url, it.url.startsWith(com.phonelauncher.core.model.NetworkPolicy.RUNTIMES_BASE_URL + "/"))
            assertTrue(it.url.endsWith("jre${it.major}-android-arm64-dict8m.tar.xz"))
            assertTrue(Regex("[0-9a-f]{64}").matches(it.sha256))
        }
        assertTrue(RuntimePins.forAbi(Abi.X86).isEmpty())
    }

    @Test
    fun pinsCoverEveryMajorForArmv7() {
        val pins = RuntimePins.forAbi(Abi.ARMEABI_V7A)
        assertEquals(all, pins.map { it.major })
        pins.forEach {
            assertTrue(it.url, it.url.endsWith("download_jre${it.major}/jre${it.major}-android-arm.tar.xz"))
            assertTrue(Regex("[0-9a-f]{64}").matches(it.sha256))
        }
    }

    @Test
    fun theNetworkGuardAllowsEveryPinnedRuntimeHost() {
        val allowed = com.phonelauncher.core.model.NetworkPolicy.ALLOWED
        (RuntimePins.ARM64 + RuntimePins.ARM).forEach { assertTrue(it.url, java.net.URI(it.url).host in allowed) }
        // Every runtime is a GitHub release asset, and the downloads redirect to these two hosts and nothing else.
        assertTrue("github.com" in allowed)
        assertTrue("release-assets.githubusercontent.com" in allowed)
        assertTrue("objects.githubusercontent.com" in allowed)
        assertFalse("raw.githubusercontent.com" in allowed)
        assertFalse("api.github.com" in allowed)
        assertFalse("githubusercontent.com" in allowed)
    }

    @Test
    fun everyRuntimeIsAPinnedGitHubReleaseAssetWithNoOtherHost() {
        val net = com.phonelauncher.core.model.NetworkPolicy
        assertEquals("https://github.com/Tapuuk/crimson-launcher/releases/download/runtimes-16k", net.RUNTIMES_BASE_URL)
        assertEquals(
            setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "repo1.maven.org"),
            net.ENGINE,
        )
        RuntimePins.ARM64.forEach {
            assertEquals(net.RUNTIMES_BASE_URL + "/jre${it.major}-android-arm64-dict8m.tar.xz", it.url)
        }
        (RuntimePins.ARM64 + RuntimePins.ARM).forEach {
            val uri = java.net.URI(it.url)
            assertEquals(it.url, "https", uri.scheme)
            assertEquals(it.url, "github.com", uri.host)
            assertEquals(it.url, emptyList<String>(), it.fallbackUrls)
        }
    }

    @Test
    fun readsTheMajorFromTheReleaseFile() {
        assertEquals(8, RuntimeManager.parseMajor("JAVA_VERSION=\"1.8.0_412\"\nOS_ARCH=\"aarch64\""))
        assertEquals(17, RuntimeManager.parseMajor("IMPLEMENTOR=x\nJAVA_VERSION=\"17.0.13\""))
        assertEquals(21, RuntimeManager.parseMajor("JAVA_VERSION=\"21\""))
        assertEquals(null, RuntimeManager.parseMajor("nothing"))
    }
}

class TarReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun readsUstarGnuLongNamesAndPaxPaths() {
        val long = "a/" + "b".repeat(120) + "/libx.so"
        val tar = TarBuilder()
            .dir("jre/")
            .file("jre/release", "JAVA_VERSION=\"17.0.1\"".toByteArray())
            .gnuLongName(long, "long".toByteArray())
            .paxPath("pax/path/file.txt", "pax".toByteArray())
            .symlink("jre/lib/link.so", "real.so")
            .tar()
        val reader = TarReader(ByteArrayInputStream(tar))
        val names = mutableListOf<Pair<String, TarReader.Type>>()
        while (true) {
            val e = reader.next() ?: break
            names += e.name to e.type
        }
        assertEquals(
            listOf(
                "jre/" to TarReader.Type.DIRECTORY,
                "jre/release" to TarReader.Type.FILE,
                long to TarReader.Type.FILE,
                "pax/path/file.txt" to TarReader.Type.FILE,
                "jre/lib/link.so" to TarReader.Type.SYMLINK,
            ),
            names,
        )
    }

    @Test
    fun refusesSymlinksThatLeadOutOfTheTarget() {
        val outside = tmp.newFolder("outside")
        val cases = listOf(
            TarBuilder().file("lib/a.so", ByteArray(1)).symlink("lib/evil", "../../outside"),
            TarBuilder().symlink("abs", outside.absolutePath),
            TarBuilder().symlink("d", ".").symlink("x", "d/../outside"),
            TarBuilder().symlink("lib/up", "..").symlink("lib/x", "up/../outside/f"),
        )
        cases.forEachIndexed { i, tar ->
            val target = tmp.newFolder("t$i")
            try {
                RuntimeManager.extractTarXz(ByteArrayInputStream(tar.tarXz()), target)
                fail("case $i: expected an IOException")
            } catch (e: java.io.IOException) {
                assertTrue(e.message, "escapes" in e.message.orEmpty())
            }
        }
        val ok = tmp.newFolder("ok")
        RuntimeManager.extractTarXz(
            ByteArrayInputStream(TarBuilder().file("lib/server/libjvm.so", ByteArray(1)).symlink("lib/l.so", "server/libjvm.so").symlink("bin/up", "../lib").tarXz()),
            ok,
        )
        assertTrue(Files.isSymbolicLink(File(ok, "bin/up").toPath()))
    }

    @Test
    fun makingWritableAndDeletingNeverFollowSymlinks() {
        val outside = tmp.newFolder("outside")
        val kept = File(outside, "kept.so").apply { writeBytes(ByteArray(1)); setWritable(false, false) }
        val root = tmp.newFolder("root")
        File(root, "lib").mkdirs()
        File(root, "lib/own.so").apply { writeBytes(ByteArray(1)); setWritable(false, false) }
        Files.createSymbolicLink(File(root, "lib/out").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "kept-link.so").toPath(), kept.toPath())

        RuntimeManager.makeWritableRecursively(root)
        assertTrue(File(root, "lib/own.so").canWrite())
        assertFalse("a file outside stays read-only", kept.canWrite())

        RuntimeManager.deleteTree(root)
        assertFalse(root.exists())
        assertTrue("files behind a link survive", kept.isFile)
        assertTrue(outside.isDirectory)
    }

    @Test
    fun refusesEntriesThatEscapeTheTarget() {
        val root = tmp.newFolder("root")
        try {
            TarReader.safeChild(root, "../evil")
            fail("expected an exception")
        } catch (_: java.io.IOException) {
        }
    }
}

class RuntimeInstallTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    private fun archive(): ByteArray = TarBuilder()
        .file("release", "JAVA_VERSION=\"21.0.5\"\nOS_ARCH=\"aarch64\"\n".toByteArray())
        .file("bin/java", "#!".toByteArray(), mode = 493)
        .file("lib/server/libjvm.so", ByteArray(64) { 1 })
        .file("lib/libfreetype.so.6", ByteArray(8) { 2 })
        .symlink("lib/libjvm-link.so", "server/libjvm.so")
        .tarXz()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun manager(
        bytes: ByteArray,
        pinnedSha: String,
        majors: List<Int> = listOf(21),
        size: Long = bytes.size.toLong(),
        primary: String? = null,
        fallbacks: List<String> = emptyList(),
        client: OkHttpClient = OkHttpClient(),
    ): RuntimeManager {
        val native = File(tmp.root, "native").apply { mkdirs() }
        File(native, "libawt_xawt.so").writeBytes(ByteArray(4))
        return RuntimeManager(
            runtimesDir = File(tmp.root, "runtimes"),
            downloadDir = File(tmp.root, "dl"),
            nativeLibDir = native,
            http = client,
            abi = Abi.ARM64_V8A,
            io = Dispatchers.IO,
            archives = majors.map { RuntimeArchive(it, Abi.ARM64_V8A, primary ?: server.url("/jre$it.tar.xz").toString(), size, pinnedSha, fallbacks) },
        )
    }

    @Test
    fun downloadsVerifiesAndUnpacksWithReadOnlyNativeLibs() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val m = manager(bytes, sha(bytes))
        var last = 0L
        val rt = m.ensureRuntime(17) { done, _ -> last = done }
        assertEquals(21, rt.majorVersion)
        assertEquals(bytes.size.toLong(), last)
        val home = File(rt.homeDir)
        val jvm = File(home, "lib/server/libjvm.so")
        assertTrue(jvm.isFile)
        assertFalse("libjvm.so must be read-only", jvm.canWrite())
        assertTrue(File(home, "lib/libfreetype.so").isFile)
        assertFalse(File(home, "lib/libfreetype.so.6").exists())
        assertTrue(File(home, "lib/libawt_xawt.so").isFile)
        assertTrue(File(home, "bin/java").canExecute())
        val link = File(home, "lib/libjvm-link.so").toPath()
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("server/libjvm.so", Files.readSymbolicLink(link).toString())
        assertEquals(listOf(rt), m.installed())
        assertFalse("the download is deleted", File(tmp.root, "dl").listFiles().orEmpty().any())

        m.ensureRuntime(21)
        assertEquals("installed runtimes are not downloaded again", 1, server.requestCount)
    }

    @Test
    fun aPrimaryHostThatRefusesTheConnectionFallsBackToTheSecondHostWithTheSamePin() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val m = manager(bytes, sha(bytes), primary = "http://127.0.0.1:$closedPort/jre21.tar.xz", fallbacks = listOf(server.url("/jre21.tar.xz").toString()))
        assertEquals(21, m.ensureRuntime(21).majorVersion)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aPrimaryHostThatTimesOutFallsBackToTheSecondHost() = runTest {
        val bytes = archive()
        val slow = MockWebServer().apply { start() }
        try {
            slow.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).headersDelay(5, TimeUnit.SECONDS).build())
            server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
            val quick = OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build()
            val m = manager(bytes, sha(bytes), primary = slow.url("/jre21.tar.xz").toString(), fallbacks = listOf(server.url("/jre21.tar.xz").toString()), client = quick)
            assertEquals(21, m.ensureRuntime(21).majorVersion)
            assertEquals(1, server.requestCount)
        } finally {
            slow.close()
        }
    }

    @Test
    fun aPrimaryHostThatAnswersWithAnErrorDoesNotFallBack() = runTest {
        val bytes = archive()
        val primary = MockWebServer().apply { start() }
        try {
            primary.enqueue(MockResponse.Builder().code(404).build())
            val m = manager(bytes, sha(bytes), primary = primary.url("/jre21.tar.xz").toString(), fallbacks = listOf(server.url("/jre21.tar.xz").toString()))
            try {
                m.ensureRuntime(21)
                fail("expected an IOException")
            } catch (e: java.io.IOException) {
                assertTrue(e.message, "HTTP 404" in e.message.orEmpty())
            }
            assertEquals(0, server.requestCount)
            assertTrue(m.installed().isEmpty())
        } finally {
            primary.close()
        }
    }

    @Test
    fun theFallbackHostIsHeldToTheSameHash() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })).build())
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val fallbackUrl = server.url("/jre21.tar.xz").toString()
        val m = manager(bytes, sha(bytes), primary = "http://127.0.0.1:$closedPort/jre21.tar.xz", fallbacks = listOf(fallbackUrl))
        try {
            m.ensureRuntime(21)
            fail("expected a HashMismatchException")
        } catch (e: HashMismatchException) {
            assertEquals(fallbackUrl, e.file)
        }
        assertTrue(m.installed().isEmpty())
        assertFalse("the bad download is deleted", File(tmp.root, "dl").listFiles().orEmpty().any())
    }

    @Test
    fun theThreeHostsAreTriedInOrderAndTheMirrorIsHeldToTheSameHash() = runTest {
        val bytes = archive()
        val closedPorts = List(2) { java.net.ServerSocket(0).use { it.localPort } }
        val dead = closedPorts.map { "http://127.0.0.1:$it/jre21.tar.xz" }
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val m = manager(bytes, sha(bytes), primary = dead[0], fallbacks = listOf(dead[1], server.url("/jre21.tar.xz").toString()))
        assertEquals(21, m.ensureRuntime(21).majorVersion)
        assertEquals("only the third host answered", 1, server.requestCount)

        val bad = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        server.enqueue(MockResponse.Builder().body(Buffer().write(bad)).build())
        val mirror = server.url("/jre21.tar.xz").toString()
        val m2 = manager(bytes, sha(bytes), primary = dead[0], fallbacks = listOf(dead[1], mirror))
        m2.remove(21)
        try {
            m2.ensureRuntime(21)
            fail("expected a HashMismatchException")
        } catch (e: HashMismatchException) {
            assertEquals(mirror, e.file)
        }
    }

    @Test
    fun theMirrorIsNotTouchedWhenTheWorkerAnswers() = runTest {
        val bytes = archive()
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val mirror = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
            val m = manager(bytes, sha(bytes), primary = "http://127.0.0.1:$closedPort/jre21.tar.xz",
                fallbacks = listOf(server.url("/jre21.tar.xz").toString(), mirror.url("/jre21.tar.xz").toString()))
            assertEquals(21, m.ensureRuntime(21).majorVersion)
            assertEquals(0, mirror.requestCount)
        } finally {
            mirror.close()
        }
    }

    private val lastHostFile get() = File(tmp.root, "runtime-last-host")
    private fun deadUrl() = "http://127.0.0.1:${java.net.ServerSocket(0).use { it.localPort }}/jre21.tar.xz"
    private fun authority(s: MockWebServer) = java.net.URI(s.url("/").toString()).authority
    private fun ok(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes)).build()

    @Test
    fun theRememberedHostMovesToTheFrontAndTheRestKeepTheirOrder() {
        val urls = listOf("https://r2.example/a.tar.xz", "https://worker.example/a.tar.xz", "https://github.example/a.tar.xz")
        assertEquals(urls, RuntimeManager.orderUrls(urls, null))
        assertEquals(urls, RuntimeManager.orderUrls(urls, "r2.example"))
        assertEquals(listOf(urls[2], urls[0], urls[1]), RuntimeManager.orderUrls(urls, "github.example"))
        assertEquals(listOf(urls[1], urls[0], urls[2]), RuntimeManager.orderUrls(urls, "worker.example"))
        assertEquals(urls, RuntimeManager.orderUrls(urls, "gone.example"))
    }

    @Test
    fun theHostThatDeliveredIsRememberedAndTriedFirstNextTime() = runTest {
        val bytes = archive()
        server.enqueue(ok(bytes))
        manager(bytes, sha(bytes), primary = deadUrl(), fallbacks = listOf(server.url("/jre21.tar.xz").toString())).ensureRuntime(21)
        assertEquals(authority(server), lastHostFile.readText())

        val first = MockWebServer().apply { start() }
        try {
            server.enqueue(ok(bytes))
            val m = manager(bytes, sha(bytes), primary = first.url("/jre21.tar.xz").toString(), fallbacks = listOf(server.url("/jre21.tar.xz").toString()))
            m.remove(21)
            assertEquals(21, m.ensureRuntime(21).majorVersion)
            assertEquals("the remembered host answered before the configured first one was tried", 0, first.requestCount)
            assertEquals(2, server.requestCount)
        } finally {
            first.close()
        }
    }

    @Test
    fun aRememberedHostThatIsDownFallsBackToTheRestInTheUsualOrderAndTheWinnerIsRemembered() = runTest {
        val bytes = archive()
        val primary = MockWebServer().apply { start() }
        val last = MockWebServer().apply { start() }
        try {
            val dead = deadUrl()
            lastHostFile.writeText(java.net.URI(dead).authority)
            primary.enqueue(ok(bytes))
            val m = manager(bytes, sha(bytes), primary = primary.url("/jre21.tar.xz").toString(), fallbacks = listOf(dead, last.url("/jre21.tar.xz").toString()))
            assertEquals(21, m.ensureRuntime(21).majorVersion)
            assertEquals(1, primary.requestCount)
            assertEquals(0, last.requestCount)
            assertEquals(authority(primary), lastHostFile.readText())
        } finally {
            primary.close(); last.close()
        }
    }

    @Test
    fun aBlankHostFileIsIgnored() = runTest {
        val bytes = archive()
        lastHostFile.writeText("  \n")
        server.enqueue(ok(bytes))
        manager(bytes, sha(bytes), primary = deadUrl(), fallbacks = listOf(server.url("/jre21.tar.xz").toString())).ensureRuntime(21)
        assertEquals(authority(server), lastHostFile.readText())
    }

    @Test
    fun aDownloadThatFailsTheHashLeavesTheRememberedHostAlone() = runTest {
        val bytes = archive()
        server.enqueue(ok(bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }))
        val m = manager(bytes, sha(bytes), primary = deadUrl(), fallbacks = listOf(server.url("/jre21.tar.xz").toString()))
        try {
            m.ensureRuntime(21)
            fail("expected a HashMismatchException")
        } catch (_: HashMismatchException) {
        }
        assertFalse(lastHostFile.exists())
    }

    @Test
    fun hostsWithAnotherHostBehindThemGiveUpConnectingSoonAndTheLastKeepsTheClientsTimeouts() {
        val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        val m = manager(ByteArray(1), "0".repeat(64), client = client)
        assertEquals(5_000, m.clientFor(last = false).connectTimeoutMillis)
        assertEquals("the transfer keeps the normal read timeout", 30_000, m.clientFor(last = false).readTimeoutMillis)
        assertEquals(15_000, m.clientFor(last = true).connectTimeoutMillis)
        assertEquals(30_000, m.clientFor(last = true).readTimeoutMillis)
    }

    @Test
    fun aWorkerThatAnswersWithAnErrorDoesNotFallBackToTheMirror() = runTest {
        val bytes = archive()
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val worker = MockWebServer().apply { start() }
        val mirror = MockWebServer().apply { start() }
        try {
            worker.enqueue(MockResponse.Builder().code(404).build())
            val m = manager(bytes, sha(bytes), primary = "http://127.0.0.1:$closedPort/jre21.tar.xz",
                fallbacks = listOf(worker.url("/jre21.tar.xz").toString(), mirror.url("/jre21.tar.xz").toString()))
            try {
                m.ensureRuntime(21)
                fail("expected an IOException")
            } catch (e: java.io.IOException) {
                assertTrue(e.message, "HTTP 404" in e.message.orEmpty())
            }
            assertEquals(0, mirror.requestCount)
        } finally {
            worker.close(); mirror.close()
        }
    }

    @Test
    fun removeDeletesTheReadOnlyRuntimeAndAllowsAFreshDownload() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val m = manager(bytes, sha(bytes))
        val home = File(m.ensureRuntime(21).homeDir)
        assertTrue(m.remove(21))
        assertFalse(home.exists())
        assertTrue(m.installed().isEmpty())
        assertFalse("removing twice is a no-op", m.remove(21))
        assertFalse("unknown majors are ignored", m.remove(99))
        m.ensureRuntime(21)
        assertEquals(2, server.requestCount)
        assertEquals(listOf(21), m.installed().map { it.majorVersion })
    }

    @Test
    fun aRemoveCutShortAfterTheMarkerLeavesAMissingRuntimeThatDownloadsAgain() = runTest {
        val bytes = archive()
        repeat(2) { server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build()) }
        val m = manager(bytes, sha(bytes))
        val home = File(m.ensureRuntime(21).homeDir)
        // A file where the folder would be moved aside makes the move fail once the marker is already gone.
        val blocker = File(tmp.root, "runtimes/jre21.removing").apply { writeText("") }
        try {
            m.remove(21)
            fail("expected the move aside to fail")
        } catch (_: java.io.IOException) {
        }
        assertTrue(home.isDirectory)
        assertFalse(File(home, RuntimeManager.MARKER).exists())
        assertTrue("a runtime without its marker counts as missing", m.installed().isEmpty())

        val restarted = manager(bytes, sha(bytes))
        restarted.ensureRuntime(21)
        assertEquals("downloaded again", 2, server.requestCount)
        assertEquals(listOf(21), restarted.installed().map { it.majorVersion })
        assertFalse("leftovers are cleaned on the next start", blocker.exists())
    }

    @Test
    fun aRuntimeArchiveWithAnEscapingSymlinkInstallsNothing() = runTest {
        val bytes = TarBuilder().file("release", "JAVA_VERSION=\"21\"".toByteArray()).symlink("lib/libawt_xawt.so", "../../../outside.so").tarXz()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val m = manager(bytes, sha(bytes))
        try {
            m.ensureRuntime(21)
            fail("expected an IOException")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, "escapes" in e.message.orEmpty())
        }
        assertTrue(m.installed().isEmpty())
        assertFalse(File(tmp.root, "outside.so").exists())
        assertFalse(File(tmp.root, "runtimes/jre21.staging").exists())
    }

    @Test
    fun removeAsksInUseUnderTheLockSoALaunchDuringAnInstallStopsIt() = runBlocking {
        val bytes = archive()
        repeat(2) { server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build()) }
        val m = manager(bytes, sha(bytes), majors = listOf(17, 21))
        val home = File(m.ensureRuntime(21).homeDir)
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val install = launch(Dispatchers.IO) { m.ensureRuntime(17) { _, _ -> holding.countDown(); release.await() } }
        assertTrue(holding.await(10, TimeUnit.SECONDS))
        val launching = AtomicBoolean(false)
        val removal = async(Dispatchers.IO) { runCatching { m.remove(21) { launching.get() } } }
        delay(200)
        launching.set(true)
        release.countDown()
        install.join()
        assertTrue(removal.await().exceptionOrNull() is RuntimeInUseException)
        assertTrue(home.isDirectory)
        assertEquals("both runtimes stay installed", 2, m.installed().size)
    }

    @Test
    fun aDownloadLargerThanItsPinnedSizeStopsAndInstallsNothing() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes + ByteArray(256 * 1024))).build())
        val m = manager(bytes, sha(bytes))
        try {
            m.ensureRuntime(21)
            fail("expected an IOException for the oversized download")
        } catch (e: java.io.IOException) {
            assertFalse("not a hash mismatch: $e", e is HashMismatchException)
            assertTrue(e.message, "larger than its pinned ${bytes.size} bytes" in e.message.orEmpty())
        }
        assertTrue(m.installed().isEmpty())
        assertFalse(File(tmp.root, "runtimes/jre21").exists())
        assertTrue("the partial download is deleted", File(tmp.root, "dl").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aHashMismatchInstallsNothing() = runTest {
        val bytes = archive()
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
        val m = manager(bytes, "0".repeat(64))
        try {
            m.ensureRuntime(21)
            fail("expected HashMismatchException")
        } catch (e: HashMismatchException) {
            assertEquals(sha(bytes), e.actual)
        }
        assertTrue(m.installed().isEmpty())
        assertFalse(File(tmp.root, "runtimes/jre21").exists())
    }
}
