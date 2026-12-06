package com.phonelauncher.diagnostics

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.SessionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class SignalsActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun startedActivitiesDriveForegroundAndBackground() {
        val events = CopyOnWriteArrayList<SessionEvent>()
        val signals = AndroidSignals(instrumentation.targetContext, DiagnosticsClock.System) { e ->
            if (e is SessionEvent.AppForeground || e is SessionEvent.AppBackground) events += e
        }
        try {
            repeat(2) {
                val activity = instrumentation.startActivitySync(
                    Intent(instrumentation.targetContext, BlankActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                instrumentation.waitForIdleSync()
                waitFor { events.size == it * 2 + 1 }
                instrumentation.runOnMainSync { activity.finish() }
                waitFor { events.size == it * 2 + 2 }
            }
            assertEquals(
                listOf("AppForeground", "AppBackground", "AppForeground", "AppBackground"),
                events.map { it::class.simpleName },
            )
        } finally {
            signals.close()
        }
    }

    private fun waitFor(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(50)
    }
}
