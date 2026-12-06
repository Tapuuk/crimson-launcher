package com.phonelauncher.boot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class BootThreadDumpTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun theDumpNamesEachThreadWithItsStateAndFrames() {
        val out = ByteArrayOutputStream()
        Boot.dumpThreads(PrintStream(out, true, "UTF-8"))
        val text = out.toString("UTF-8")
        assertTrue(text, text.startsWith("PhoneLauncher: thread dump\n"))
        assertTrue(text, text.contains("\"${Thread.currentThread().name}\" RUNNABLE"))
        assertTrue(text, text.contains("com.phonelauncher.boot.BootThreadDumpTest.theDumpNamesEachThreadWithItsStateAndFrames("))
    }

    @Test
    fun aRequestFileIsAnsweredOnStderrAndDeleted() {
        val request = File(tmp.root, "thread-dump")
        val err = System.err
        val out = ByteArrayOutputStream()
        System.setErr(PrintStream(out, true, "UTF-8"))
        try {
            Boot.watchThreadDumpRequests(request.path)
            request.createNewFile()
            val deadline = System.currentTimeMillis() + 5_000
            while (request.exists() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        } finally {
            System.setErr(err)
        }
        assertFalse("the request is deleted once answered", request.exists())
        val text = out.toString("UTF-8")
        assertTrue(text, text.contains("PhoneLauncher: thread dump"))
        assertTrue(text, text.contains("\"pl-thread-dump\" RUNNABLE daemon"))
    }

    @Test
    fun theWatchEndsAtTheFirstFrame() {
        val request = File(tmp.root, "thread-dump")
        val watcher = Boot.watchThreadDumpRequests(request.path)!!
        File(request.path + Boot.DONE_SUFFIX).createNewFile()
        watcher.join(5_000)
        assertFalse("the watcher still polls after the first frame", watcher.isAlive)
    }

    @Test
    fun theLauncherWritesTheDoneFileBootWatchesFor() {
        val channel = com.phonelauncher.engine.launch.GameChannel(tmp.root)
        assertEquals(channel.threadDumpRequest.path + Boot.DONE_SUFFIX, channel.threadDumpDone.path)
    }
}
