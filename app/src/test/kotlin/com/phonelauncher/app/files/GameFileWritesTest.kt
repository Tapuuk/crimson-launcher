package com.phonelauncher.app.files

import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.launch.InstanceBusyException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
class GameFileWritesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closer = HandlerThread("test-close").apply { start() }
    private val handler = Handler(closer.looper)
    private val world by lazy { FakeWorld(tmp.newFolder("world"), scope, Dispatchers.IO) }
    private val writes by lazy { GameFileWrites(world.edits, scope) }
    private val file by lazy { tmp.newFile("a.jar") }
    private val write = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE

    @After fun tearDown() {
        scope.cancel()
        closer.quitSafely()
    }

    private fun refusal(block: () -> Unit): Throwable? = runCatching(block).exceptionOrNull()

    private fun assertRefused(gameRunning: Boolean) {
        val busy = refusal { writes.change(ID) { fail("changed while busy") } }
        assertTrue("$busy", busy is InstanceBusyException && busy.gameRunning == gameRunning)
        assertTrue(refusal { writes.openForWrite(ID, file, write, handler).close() } is FileNotFoundException)
    }

    private fun assertAllowed() {
        assertEquals(1, writes.change(ID) { 1 })
        writes.openForWrite(ID, file, write, handler).close()
    }

    @Test fun filesCanNotChangeWhileAnotherChangeHoldsTheGame() {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val other = scope.launch { world.edits.edit(ID) { held.complete(Unit); release.await() } }
        runBlocking { held.await() }

        assertRefused(gameRunning = false)
        assertEquals(1, writes.change("another-game") { 1 })

        release.complete(Unit)
        runBlocking { other.join() }
        assertAllowed()
    }

    @Test fun filesCanNotChangeWhileTheGameRuns() {
        File(world.paths.root, "running-game").writeText(ID)
        world.gameProcessAlive = true
        assertRefused(gameRunning = true)
        assertEquals(1, writes.change("another-game") { 1 })

        world.gameProcessAlive = false
        assertAllowed()
    }

    @Test fun aFileOpenForWritingHoldsTheGameUntilItCloses() {
        val pfd = writes.openForWrite(ID, file, write, handler)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            out.write("jar".toByteArray())
            out.flush()
            assertTrue(refusal { writes.change(ID) { } } is InstanceBusyException)
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (runCatching { writes.change(ID) { } }.isFailure) {
            if (System.currentTimeMillis() > deadline) fail("still held after the file closed")
            Thread.sleep(20)
        }
        assertEquals("jar", file.readText())
    }

    @Test fun openForWriteRunsOnClosedAfterCloseAndLockRelease() {
        var closedCount = 0
        var lockFreeInCallback = false
        val pfd = writes.openForWrite(ID, file, write, handler) {
            lockFreeInCallback = runCatching { writes.change(ID) { 1 } }.isSuccess
            closedCount++
        }
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            out.write("mod".toByteArray())
            out.flush()
            assertEquals(0, closedCount)
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (closedCount == 0) {
            if (System.currentTimeMillis() > deadline) fail("onClosed did not run after close")
            Thread.sleep(20)
        }
        assertEquals(1, closedCount)
        assertTrue(lockFreeInCallback)
    }

    @Test fun openForWriteDoesNotRunOnClosedWhenInstanceIsBusy() {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val other = scope.launch { world.edits.edit(ID) { held.complete(Unit); release.await() } }
        runBlocking { held.await() }

        var closedCount = 0
        val failed = refusal { writes.openForWrite(ID, file, write, handler) { closedCount++ }.close() }
        assertTrue(failed is FileNotFoundException)

        release.complete(Unit)
        runBlocking { other.join() }
        assertEquals(0, closedCount)
    }

    @Test fun aDocumentBelongsToTheGameNamedByItsFirstPart() {
        assertEquals("abc", GameFileWrites.instanceOf("abc/mods/a.jar"))
        assertEquals("abc", GameFileWrites.instanceOf("abc"))
    }

    private companion object {
        const val ID = "game-1"
    }
}
