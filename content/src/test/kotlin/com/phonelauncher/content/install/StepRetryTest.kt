package com.phonelauncher.content.install

import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.FailureKind
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.HostUnreachableException
import com.phonelauncher.core.model.InstallProgress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

class StepRetryTest {
    private val downloader = object : Downloader {
        override suspend fun download(request: DownloadRequest): File = File(request.destPath)
        override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> =
            flowOf(DownloadProgress(requests.size, requests.size, 1_500_000, 1_500_000, null))
    }
    private val events = mutableListOf<InstallProgress>()
    private val sink = ProgressSink(downloader, waitMs = { 0 }) { events += it }

    private fun timeout() = HostUnreachableException("maven.fabricmc.net", FailureKind.TIMEOUT, SocketTimeoutException("failed to connect"))

    @Test
    fun aStepThatFailsOnTheNetworkRunsAgainUpToThreeTimes() = runTest {
        var calls = 0
        val result = sink.retrying(InstallStep.LOADER) {
            if (++calls < 4) throw timeout()
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(4, calls)
    }

    @Test
    fun afterTheThirdRetryTheStepFailsWithTheCountAndTheCause() = runTest {
        var calls = 0
        try {
            sink.step(InstallStep.LOADER)
            sink.expect(InstallStep.LOADER, 9)
            sink.retrying(InstallStep.LOADER) { calls++; throw timeout() }
            fail("expected a failure")
        } catch (e: StepFailedException) {
            assertEquals(4, calls)
            assertEquals(4, e.attempts)
            val failure = e.toFailure(sink).failure!!
            assertEquals(FailureKind.TIMEOUT, failure.kind)
            assertEquals("maven.fabricmc.net", failure.host)
            assertEquals(4, failure.attempts)
            assertEquals("LOADER", failure.stepCode)
            assertEquals("Getting the mod loader", failure.stepText)
            assertEquals(0, failure.doneFiles)
            assertEquals(9, failure.totalFiles)
            assertTrue(failure.resumable)
        }
    }

    @Test
    fun aDamagedFileIsNotRetried() = runTest {
        var calls = 0
        try {
            sink.retrying(InstallStep.GAME_FILES) { calls++; throw HashMismatchException("a.jar", "1", "2") }
            fail("expected a failure")
        } catch (_: HashMismatchException) {
            assertEquals(1, calls)
        }
    }

    @Test
    fun anOrdinaryIoErrorIsRetriedButAHostThatIsBlockedIsNot() = runTest {
        var io = 0
        sink.retrying(InstallStep.ASSETS) { if (++io < 2) throw IOException("reset") }
        assertEquals(2, io)
        var blocked = 0
        try {
            sink.retrying(InstallStep.ASSETS) { blocked++; throw com.phonelauncher.core.net.BlockedHostIOException("example.com") }
        } catch (_: IOException) {
        }
        assertEquals(1, blocked)
    }

    @Test
    fun theFailureTellsHowFarTheDownloadGot() = runTest {
        sink.download(InstallStep.MODPACK_FILES, listOf(DownloadRequest("https://cdn.modrinth.com/a", "/tmp/a"), DownloadRequest("https://cdn.modrinth.com/b", "/tmp/b")))
        val failure = IOException("boom").toFailure(sink).failure!!
        assertEquals("MODPACK_FILES", failure.stepCode)
        assertEquals(2, failure.doneFiles)
        assertEquals(2, failure.totalFiles)
        assertNull(failure.host)
    }
}
