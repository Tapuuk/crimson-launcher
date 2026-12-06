package com.phonelauncher.app.update

import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val apkBytes = ByteArray(200_000) { (it % 251).toByte() }
    private val apkSha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }
    private var now = 1_000_000_000_000L
    private var gameAlive = false
    private val store = MemoryStore()
    private val signers = FakeSigners()
    private val installer = FakeInstaller()

    private val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
    private val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()

    @Before fun setUp() {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory())
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun manager(installed: Long = 1296, enabled: Boolean = true, maxApkBytes: Long = 256L * 1024 * 1024) = UpdateManager(
        UpdateConfig(enabled, "Tapuuk/crimson-launcher", installed, apiBase = server.url("/").toString().trimEnd('/')),
        OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(), store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
        CoroutineScope(UnconfinedTestDispatcher()), Dispatchers.Unconfined, { now }, maxApkBytes,
    )

    private fun releases(vararg codes: Int, digest: String? = apkSha) = MockResponse.Builder().body(
        "[" + codes.joinToString(",") { code ->
            val d = digest?.let { ""","digest":"sha256:$it"""" } ?: ""
            """{"tag_name":"test-$code","prerelease":true,"assets":[{"name":"crimson-launcher-$code.apk","size":${apkBytes.size},
               "browser_download_url":"${server.url("/download/crimson-launcher-$code.apk")}"$d}]}"""
        } + "]",
    ).build()

    private fun apk() = MockResponse.Builder().body(okio.Buffer().write(apkBytes)).build()

    @Test
    fun checkReadsTheRepoReleasesAndOffersTheNewest() = runTest {
        server.enqueue(releases(1300, 1310, 1200))
        val m = manager()
        m.check(manual = true)
        val request = server.takeRequest()
        assertEquals("/repos/Tapuuk/crimson-launcher/releases?per_page=30", request.target)
        assertEquals("application/vnd.github+json", request.headers["Accept"])
        assertEquals(1310, (m.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun equalOrLowerVersionsAreUpToDate() = runTest {
        server.enqueue(releases(1296, 1100))
        val m = manager()
        m.check(manual = true)
        assertEquals(UpdateState.UpToDate, m.state.value)
    }

    @Test
    fun rateLimitAndMissingRepoFailQuietly() = runTest {
        for (code in listOf(403, 404, 429)) {
            server.enqueue(MockResponse.Builder().code(code).body("""{"message":"x"}""").build())
            val auto = manager()
            auto.check(manual = false)
            assertEquals(UpdateState.Idle, auto.state.value)
            server.enqueue(MockResponse.Builder().code(code).build())
            val manual = manager()
            manual.check(manual = true)
            assertEquals(UpdateState.CheckFailed, manual.state.value)
        }
    }

    @Test
    fun anUnreadableListKeepsTheKnownUpdate() = runTest {
        server.enqueue(releases(1310))
        val m = manager()
        m.check(manual = false)
        val checkedAt = store.lastCheckMs
        now += UpdateThrottle.INTERVAL_MS
        server.enqueue(MockResponse.Builder().body("<html>GitHub is down</html>").build())
        m.check(manual = false)
        assertEquals(1310, (m.state.value as UpdateState.Available).update.versionCode)
        assertEquals(1310, store.cachedUpdate?.versionCode)
        assertEquals(checkedAt, store.lastCheckMs)
    }

    @Test
    fun startupChecksAtMostEverySixHours() {
        repeat(3) { server.enqueue(releases()) }
        val m = manager()
        m.checkOnStart()
        now += 60_000
        m.checkOnStart()
        manager().checkOnStart()
        assertEquals(1, server.requestCount)
        now += UpdateThrottle.INTERVAL_MS
        manager().checkOnStart()
        assertEquals(2, server.requestCount)
        m.checkNow()
        assertEquals("the Settings check ignores the throttle", 3, server.requestCount)
    }

    @Test
    fun disabledBuildsNeverCheck() {
        val m = manager(enabled = false)
        m.checkOnStart()
        m.checkNow()
        assertEquals(0, server.requestCount)
    }

    @Test
    fun verifiedDownloadIsInstalledAndDeleted() = runTest {
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        assertEquals(1, installer.installed.size)
        assertArrayEquals(apkBytes, installer.installed.single())
        assertTrue(m.state.value is UpdateState.Installing)
        assertFalse(tmp.root.resolve("update").exists())
        m.installEnded(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertTrue(m.state.value is UpdateState.Available)
        m.installEnded(PackageInstaller.STATUS_FAILURE)
        assertEquals(UpdateError.INSTALL_FAILED, (m.state.value as UpdateState.Failed).error)
    }

    @Test
    fun digestMismatchIsRefusedAndDeleted() = runTest {
        server.enqueue(releases(1300, digest = "0".repeat(64)))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        assertEquals(UpdateError.DIGEST_MISMATCH, (m.state.value as UpdateState.Failed).error)
        assertTrue(installer.installed.isEmpty())
        assertFalse(tmp.root.resolve("update").exists())
    }

    @Test
    fun otherSignerIsRefusedAndDeleted() = runTest {
        signers.archive = "com.phonelauncher" to setOf("someone-else")
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        assertEquals(UpdateError.OTHER_SIGNER, (m.state.value as UpdateState.Failed).error)
        assertTrue(installer.installed.isEmpty())
        assertFalse(tmp.root.resolve("update").exists())
    }

    @Test
    fun neverInstallsWhileTheGameRuns() = runTest {
        server.enqueue(releases(1300))
        val m = manager()
        m.check(manual = false)
        gameAlive = true
        m.start()
        assertEquals(UpdateError.GAME_RUNNING, (m.state.value as UpdateState.Failed).error)
        assertEquals("nothing downloaded", 1, server.requestCount)
    }

    @Test
    fun asksForTheInstallPermissionThenResumes() = runTest {
        installer.allowed = false
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        assertTrue(m.state.value is UpdateState.NeedsPermission)
        m.resumeAfterPermission()
        assertTrue("still not allowed", m.state.value is UpdateState.NeedsPermission)
        installer.allowed = true
        m.resumeAfterPermission()
        assertEquals(1, installer.installed.size)
    }

    @Test
    fun dismissHidesThatVersionUntilANewerOne() = runTest {
        server.enqueue(releases(1300))
        val m = manager()
        m.check(manual = false)
        m.dismiss()
        assertEquals(1300, store.dismissedCode)
        assertEquals(1300, m.dismissed.value)
        assertEquals(1300, manager().dismissed.value)
    }

    @Test
    fun offlineStartupDoesNotBurnThrottleWindow() {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(releases(1300))
        val m = manager()

        m.checkOnStart()
        assertEquals(0L, store.lastCheckMs)
        assertEquals(UpdateState.Idle, m.state.value)

        now += 1_000L
        m.checkOnStart()
        assertEquals(now, store.lastCheckMs)
        assertEquals(1300, (m.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun misnamedOrDowngradeApkIsRefusedAndDeleted() = runTest {
        signers.archiveVersionCode = 1295L
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        assertEquals(UpdateError.INSTALL_FAILED, (m.state.value as UpdateState.Failed).error)
        assertTrue(installer.installed.isEmpty())
        assertFalse(tmp.root.resolve("update").exists())
    }

    @Test
    fun oversizedApkIsRefusedBeforeInstalling() = runTest {
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager(maxApkBytes = 1024L)
        m.check(manual = false)
        m.start()
        assertEquals(UpdateError.OFFLINE, (m.state.value as UpdateState.Failed).error)
        assertTrue(installer.installed.isEmpty())
        assertFalse(tmp.root.resolve("update").exists())
    }

    @Test
    fun cancelledDownloadPropagatesCancellationAndCleansDir() = runTest {
        server.enqueue(releases(1300))
        server.enqueue(
            MockResponse.Builder()
                .body(okio.Buffer().write(apkBytes))
                .throttleBody(1024, 50, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build(),
        )
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", 1296, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(),
            store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
            CoroutineScope(Dispatchers.IO), Dispatchers.IO, { now },
        )
        m.check(manual = false)
        val update = (m.state.value as UpdateState.Available).update
        var caught: Throwable? = null
        val dl = launch(Dispatchers.IO) {
            try {
                m.download(update)
            } catch (e: CancellationException) {
                caught = e
            }
        }
        while (m.state.value !is UpdateState.Downloading) Thread.sleep(5)
        dl.cancel()
        dl.join()
        assertTrue(caught is CancellationException)
        assertTrue(installer.installed.isEmpty())
        assertFalse(tmp.root.resolve("update").exists())
    }

    @Test
    fun installingStateCanRecoverOnResumeDismissAndManualCheck() = runTest {
        server.enqueue(releases(1300))
        server.enqueue(apk())
        val m = manager()
        m.check(manual = false)
        m.start()
        val confirm = Intent("com.example.CONFIRM")
        m.installNeedsConfirmation(confirm)
        assertEquals(confirm, m.confirmIntent())
        assertFalse((m.state.value as UpdateState.Installing).canRecover)

        // Foreground return unblocks recovery while keeping pending confirm intent.
        m.resume()
        assertTrue((m.state.value as UpdateState.Installing).canRecover)
        assertEquals(confirm, m.confirmIntent())

        // Dismiss abandons the session and leaves Installing cleanly.
        m.dismiss()
        assertEquals(1, installer.abandoned)
        assertEquals(null, m.confirmIntent())
        assertTrue(m.state.value is UpdateState.Available)

        // Manual check also clears a wedged Installing state.
        server.enqueue(apk())
        server.enqueue(releases())
        m.start()
        assertTrue(m.state.value is UpdateState.Installing)
        m.check(manual = true)
        assertEquals(2, installer.abandoned)
        assertEquals(UpdateState.UpToDate, m.state.value)
    }

    @Test
    fun settingsChecksOncePerSessionUntilRestart() {
        repeat(3) { server.enqueue(releases(1300)) }
        val m = manager()
        m.checkOnSettings()
        assertEquals(1300, (m.state.value as UpdateState.Available).update.versionCode)
        m.checkOnSettings()
        m.checkOnSettings()
        assertEquals("later visits reuse the result", 1, server.requestCount)
        manager().checkOnSettings()
        assertEquals("a restart checks again, ignoring the six-hour throttle", 2, server.requestCount)
    }

    @Test
    fun startupCheckCountsForTheSession() {
        server.enqueue(releases(1300))
        val m = manager()
        m.checkOnStart()
        m.checkOnSettings()
        assertEquals(1, server.requestCount)
    }

    @Test
    fun failedSettingsCheckRetriesOnTheNextVisit() {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(releases(1300))
        val m = manager()
        m.checkOnSettings()
        assertEquals(UpdateState.Idle, m.state.value)
        m.checkOnSettings()
        assertEquals(2, server.requestCount)
        assertEquals(1300, (m.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun manualCheckAlwaysScansAgain() {
        server.enqueue(releases(1300))
        server.enqueue(releases(1310))
        val m = manager()
        m.checkOnSettings()
        m.checkNow()
        assertEquals(2, server.requestCount)
        assertEquals(1310, (m.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun foundUpdateIsRestoredAfterRestartEvenOffline() {
        server.enqueue(releases(1300))
        manager().checkOnStart()
        assertEquals(1300, store.cachedUpdate?.versionCode)

        server.enqueue(MockResponse.Builder().code(503).build())
        val restarted = manager()
        assertEquals(1300, (restarted.state.value as UpdateState.Available).update.versionCode)
        restarted.checkOnSettings()
        assertEquals("offline keeps the cached update", 1300, (restarted.state.value as UpdateState.Available).update.versionCode)
        assertEquals(1300, store.cachedUpdate?.versionCode)

        server.enqueue(MockResponse.Builder().code(429).build())
        restarted.checkNow()
        assertEquals("a failed manual check keeps Update", 1300, (restarted.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun cachedUpdateIsDroppedOnceInstalled() {
        store.cachedUpdate = AppUpdate(1300, "test-1300", "https://x/crimson-launcher-1300.apk", apkSha, 10)
        assertEquals(UpdateState.Idle, manager(installed = 1300).state.value)
        assertEquals(null, store.cachedUpdate)
    }

    @Test
    fun newerReleaseReplacesTheCachedUpdate() {
        val cached = AppUpdate(1300, "test-1300", "https://x/crimson-launcher-1300.apk", apkSha, 10)
        store.cachedUpdate = cached
        lateinit var m: UpdateManager
        var during: Pair<UpdateState, Boolean>? = null
        val newer = releases(1300, 1320)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                during = m.state.value to m.checking.value
                return newer
            }
        }
        m = manager()
        m.checkOnSettings()
        assertEquals("the cached update stays visible while checking", UpdateState.Available(cached) to true, during)
        assertFalse(m.checking.value)
        assertEquals(1320, (m.state.value as UpdateState.Available).update.versionCode)
        assertEquals(1320, store.cachedUpdate?.versionCode)
    }

    @Test
    fun manualRescanKeepsAKnownUpdateOnScreen() {
        server.enqueue(releases(1300))
        val m = manager()
        m.checkNow()
        var during: Pair<UpdateState, Boolean>? = null
        val again = releases(1300)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                during = m.state.value to m.checking.value
                return again
            }
        }
        m.checkNow()
        assertTrue("never collapses to Checking", during?.first is UpdateState.Available)
        assertEquals(true, during?.second)
        assertFalse(m.checking.value)
    }

    @Test
    fun cachedUpdateAndDismissedBuildLoadOnTheIoDispatcher() = runTest {
        store.cachedUpdate = AppUpdate(1300, "test-1300", "https://example.invalid/a.apk", apkSha, apkBytes.size.toLong())
        store.dismissedCode = 1299
        val io = StandardTestDispatcher(testScheduler)
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", 1296, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(), store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)), io, { now },
        )
        assertEquals(UpdateState.Idle, m.state.value)
        assertEquals(0, m.dismissed.value)
        advanceUntilIdle()
        assertEquals(1300, (m.state.value as UpdateState.Available).update.versionCode)
        assertEquals(1299, m.dismissed.value)
    }

    @Test
    fun startupCheckReadsTheThrottleOffTheCallerThread() = runTest {
        store.dismissedCode = 1299
        val io = StandardTestDispatcher(testScheduler)
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", 1296, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(), store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)), io, { now },
        )
        server.enqueue(releases(1300))
        m.checkOnStart()
        advanceUntilIdle()
        assertEquals(1299, m.dismissed.value)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (m.state.value !is UpdateState.Available && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(1300, (m.state.value as UpdateState.Available).update.versionCode)
    }

    @Test
    fun startupCheckSkipsWithinTheThrottle() = runTest {
        store.lastCheckMs = now - 1_000
        val m = manager()
        m.checkOnStart()
        assertEquals(0, server.requestCount)
        assertEquals(UpdateState.Idle, m.state.value)
    }

    @Test
    fun upToDateOrInstalledClearsTheCache() = runTest {
        server.enqueue(releases(1300))
        server.enqueue(releases())
        val m = manager()
        m.checkNow()
        assertEquals(1300, store.cachedUpdate?.versionCode)
        m.checkNow()
        assertEquals(UpdateState.UpToDate, m.state.value)
        assertEquals(null, store.cachedUpdate)

        server.enqueue(releases(1300))
        server.enqueue(apk())
        val n = manager()
        n.checkNow()
        n.start()
        assertTrue(n.state.value is UpdateState.Installing)
        assertEquals(1300, store.cachedUpdate?.versionCode)
        n.installEnded(PackageInstaller.STATUS_SUCCESS)
        assertEquals(null, store.cachedUpdate)
        assertEquals(UpdateState.Idle, manager().state.value)
    }

    @Test
    fun startSucceedsWhileAutoScanIsInFlight() {
        val cached = AppUpdate(1300, "test-1300", "${server.url("/download/crimson-launcher-1300.apk")}", apkSha, apkBytes.size.toLong())
        store.cachedUpdate = cached
        val autoScanEntered = CountDownLatch(1)
        val releaseAutoScan = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.startsWith("/repos/") -> {
                    autoScanEntered.countDown()
                    releaseAutoScan.await(5, TimeUnit.SECONDS)
                    releases(1300)
                }
                else -> apk()
            }
        }
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", 1296, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(),
            store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
            CoroutineScope(Dispatchers.IO), Dispatchers.IO, { now },
        )
        try {
            m.checkOnSettings()
            assertTrue("auto-scan never started", autoScanEntered.await(5, TimeUnit.SECONDS))
            m.start()

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (installer.installed.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(1, installer.installed.size)
            assertTrue(m.state.value is UpdateState.Installing)
            assertFalse(m.checking.value)
        } finally {
            releaseAutoScan.countDown()
        }
    }

    @Test
    fun checkNowCancelsInFlightAutoScanAndCompletes() {
        val autoScanEntered = CountDownLatch(1)
        val releaseAutoScan = CountDownLatch(1)
        val requests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (requests.incrementAndGet() == 1) {
                    autoScanEntered.countDown()
                    releaseAutoScan.await(5, TimeUnit.SECONDS)
                    releases(1300)
                } else {
                    releases(1320)
                }
            }
        }
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", 1296, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(),
            store, signers, installer, { gameAlive }, tmp.root.resolve("update"),
            CoroutineScope(Dispatchers.IO), Dispatchers.IO, { now },
        )
        try {
            m.checkOnSettings()
            assertTrue("auto-scan never started", autoScanEntered.await(5, TimeUnit.SECONDS))
            m.checkNow()

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while ((m.state.value as? UpdateState.Available)?.update?.versionCode != 1320 && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
            assertEquals(1320, (m.state.value as UpdateState.Available).update.versionCode)
            assertFalse(m.checking.value)
        } finally {
            releaseAutoScan.countDown()
        }
    }
}
