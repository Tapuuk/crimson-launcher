package com.phonelauncher.diagnostics

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File

/** Records a session in its own process (":recorder"), the way the engine records from :game. */
class RemoteRecorderService : Service() {
    private val thread = HandlerThread("remote-recorder").apply { start() }
    private var session: RecordingSession? = null

    private val messenger = Messenger(object : Handler(thread.looper) {
        override fun handleMessage(msg: Message) {
            val reply = Message.obtain(null, msg.what)
            when (msg.what) {
                MSG_START -> {
                    val root = File(msg.data.getString(KEY_ROOT)!!)
                    val paths = DevicePaths(root)
                    val recorder = SessionRecorder(paths, AndroidSessionEnvironment(this@RemoteRecorderService, paths), SessionRegistry(), Dispatchers.IO)
                    val s = recorder.start(sessionStart())
                    val gameDir = File(root, "game").apply { mkdirs() }
                    s.attach(DeviceHandle(RealtimeFrames(), gameDir))
                    session = s
                    reply.data = Bundle().apply {
                        putInt(KEY_PID, Process.myPid())
                        putString(KEY_DIR, s.dir.absolutePath)
                    }
                }
                MSG_STOP -> {
                    session?.let { s ->
                        s.close(ExitInfo(0, null, ExitReason.NORMAL, System.currentTimeMillis()))
                        runBlocking { s.awaitClosed() }
                    }
                    session = null
                }
            }
            msg.replyTo.send(reply)
        }
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val MSG_START = 1
        const val MSG_STOP = 2
        const val KEY_ROOT = "root"
        const val KEY_PID = "pid"
        const val KEY_DIR = "dir"
    }
}
