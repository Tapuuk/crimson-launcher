package com.phonelauncher.app

import com.phonelauncher.app.ui.instance.servers.PingGate
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PingGateTest {
    private val started = mutableListOf<String>()
    private val jobs = mutableMapOf<String, Job>()
    private val quickStarted = mutableListOf<String>()
    private val gate = PingGate { address -> started += address; Job().also { jobs[address] = it } }

    @Test
    fun nothingIsPingedWhileThePageIsHidden() {
        gate.request("a.example")
        gate.request("b.example")
        gate.request("a.example")
        assertTrue(started.isEmpty())
        gate.setVisible(true)
        assertEquals(listOf("a.example", "b.example"), started)
        gate.request("b.example")
        assertEquals(2, started.size)
    }

    @Test
    fun hidingCutsPingsOffAndShowingStartsThemAgain() {
        gate.setVisible(true)
        gate.request("a.example")
        val first = jobs.getValue("a.example")
        gate.setVisible(false)
        assertTrue(first.isCancelled)
        assertTrue(gate.isPending("a.example"))
        gate.setVisible(true)
        assertEquals(listOf("a.example", "a.example"), started)
        assertFalse(jobs.getValue("a.example").isCancelled)
    }

    @Test
    fun aFinishedPingIsNoLongerPending() {
        gate.setVisible(true)
        gate.request("a.example")
        val job = jobs.getValue("a.example") as CompletableJob
        job.complete()
        gate.finished("a.example", job)
        assertFalse(gate.isPending("a.example"))
    }

    @Test
    fun aPingThatEndsBeforeStartReturnsIsNotKept() {
        val quick = PingGate { address -> Job().also { it.complete(); quickStarted += address } }
        quick.setVisible(true)
        quick.request("a.example")
        assertFalse(quick.isPending("a.example"))
        quick.request("a.example")
        assertEquals(2, quickStarted.size)
    }

    @Test
    fun deletedServersAreDroppedFromTheQueueAndStopped() {
        gate.request("gone.example")
        gate.request("kept.example")
        gate.retain(setOf("kept.example"))
        gate.setVisible(true)
        assertEquals(listOf("kept.example"), started)
        gate.retain(emptySet())
        assertTrue(jobs.getValue("kept.example").isCancelled)
        assertFalse(gate.isPending("kept.example"))
    }
}
