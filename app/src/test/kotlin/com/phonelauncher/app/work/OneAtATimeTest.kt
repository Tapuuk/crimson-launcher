package com.phonelauncher.app.work

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class OneAtATimeTest {
    @Test
    fun twoClaimsAtOnceStartOnlyOneJob() = runTest {
        val slot = OneAtATime()
        var running = false
        var started = 0
        suspend fun claim() = slot.startUnlessBusy({ running }) {
            delay(100)
            started++
            running = true
            "job"
        }
        val a = async { claim() }
        val b = async { claim() }
        assertEquals(listOf("job", null), listOf(a.await(), b.await()))
        assertEquals(1, started)
    }

    @Test
    fun aClaimAfterTheJobFinishedStartsAgain() = runTest {
        val slot = OneAtATime()
        var running = false
        assertEquals("one", slot.startUnlessBusy({ running }) { running = true; "one" })
        running = false
        assertEquals("two", slot.startUnlessBusy({ running }) { running = true; "two" })
    }
}
