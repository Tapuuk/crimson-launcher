package com.phonelauncher.app.ui.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class LanguageChoiceTest {
    @Test
    fun readsOnceOnTheIoDispatcherAndKeepsTheResult() = runTest {
        val pool = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }
        try {
            var reads = 0
            var thread: String? = null
            val once = OnceOnIo { reads++; thread = Thread.currentThread().name; true }
            assertNull(once.known)
            assertTrue(once.get(pool.asCoroutineDispatcher()))
            assertTrue(once.get(StandardTestDispatcher(testScheduler)))
            assertEquals(1, reads)
            assertEquals("fake-io", thread)
            assertEquals(true, once.known)
        } finally {
            pool.shutdown()
        }
    }
}
