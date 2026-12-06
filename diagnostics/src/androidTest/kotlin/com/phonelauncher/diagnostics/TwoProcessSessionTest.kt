package com.phonelauncher.diagnostics

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** The recorder runs in the ":recorder" process; the store reads from this test process, as :app's UI would. */
@RunWith(AndroidJUnit4::class)
class TwoProcessSessionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private val replies = ArrayBlockingQueue<Message>(4)
    private val replyThread = HandlerThread("replies").apply { start() }
    private val replyTo = Messenger(object : Handler(replyThread.looper) {
        override fun handleMessage(msg: Message) {
            replies.put(Message.obtain(msg))
        }
    })
    private var service: Messenger? = null
    private val bound = ArrayBlockingQueue<Messenger>(1)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            bound.put(Messenger(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    @Before
    fun setUp() {
        root = File(context.filesDir, "diag-2p-${SystemClock.elapsedRealtimeNanos()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        runCatching { context.unbindService(connection) }
        replyThread.quitSafely()
        root.deleteRecursively()
    }

    private fun bind(): Messenger {
        assertTrue(context.bindService(Intent(context, RemoteRecorderService::class.java), connection, Context.BIND_AUTO_CREATE))
        return bound.poll(10, TimeUnit.SECONDS)!!.also { service = it }
    }

    private fun call(what: Int, data: Bundle = Bundle()): Message {
        replies.clear()
        service!!.send(Message.obtain(null, what).apply { this.data = data; replyTo = this@TwoProcessSessionTest.replyTo })
        return replies.poll(30, TimeUnit.SECONDS)!!
    }

    private fun startRemote(): Pair<Int, File> {
        val reply = call(RemoteRecorderService.MSG_START, Bundle().apply { putString(RemoteRecorderService.KEY_ROOT, root.absolutePath) })
        return reply.data.getInt(RemoteRecorderService.KEY_PID) to File(reply.data.getString(RemoteRecorderService.KEY_DIR)!!)
    }

    @Test
    fun storeInAnotherProcessSeesLiveEndedAndDeadSessions() = runBlocking {
        val paths = DevicePaths(root)
        val store = FileSessionStore(paths, SessionRegistry(), AndroidStoreEnvironment(context), Dispatchers.IO)
        val emissions = Channel<List<SessionSummary>>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.IO) { store.sessions("inst1").collect { emissions.send(it) } }
        suspend fun until(what: String, check: (List<SessionSummary>) -> Boolean): List<SessionSummary> =
            withTimeout(15_000) {
                var last: List<SessionSummary>
                do {
                    last = emissions.receive()
                } while (!check(last))
                last
            }
        try {
            until("empty list") { it.isEmpty() }
            bind()

            val (pid, dir) = startRemote()
            assertNotEquals(Process.myPid(), pid)
            val live = until("live session") { l -> l.any { it.dirPath == dir.absolutePath } }
            assertNull("still recording", live.single().endedAtEpochMs)
            assertTrue(store.isLive(dir))

            Thread.sleep(2_000)
            assertEquals(emptyList<File>(), store.applyRetention(maxSessions = 0, maxBytes = 0))
            assertTrue("retention deleted a live session from another process", dir.exists())

            call(RemoteRecorderService.MSG_STOP)
            val ended = until("normal end") { l -> l.any { it.dirPath == dir.absolutePath && it.exit != null } }
            assertEquals(ExitReason.NORMAL, ended.single().exit!!.reason)
            assertTrue(ended.single().stats!!.frameCount > 60)

            val (pid2, dir2) = startRemote()
            assertEquals(pid, pid2)
            until("second live session") { l -> l.any { it.dirPath == dir2.absolutePath && it.endedAtEpochMs == null } }
            Thread.sleep(3_000)
            Process.killProcess(pid2)
            val gone = SystemClock.elapsedRealtime() + 10_000
            while (File("/proc/$pid2").exists() && SystemClock.elapsedRealtime() < gone) Thread.sleep(50)
            assertFalse("recorder process still alive", File("/proc/$pid2").exists())

            val stats = store.stats(dir2)
            val record = DiagnosticsJson.readRecord(dir2)!!
            assertEquals(ExitReason.KILLED_BY_SYSTEM, record.exit!!.reason)
            assertTrue(record.endInferred)
            assertFalse(File(dir2, SessionFiles.RECORDING_MARKER).exists())
            assertTrue(File(dir2, SessionFiles.STATS_CACHE_JSON).isFile)
            assertTrue("inferred end ${record.endedAtEpochMs} is before the start", record.endedAtEpochMs!! >= record.startedAtEpochMs + 1_000)
            assertTrue(stats.frameCount > 60)
        } finally {
            collector.cancel()
        }
    }
}
