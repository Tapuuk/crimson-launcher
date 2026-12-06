package com.phonelauncher.app

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.launch.KeepAliveCoordinator
import com.phonelauncher.app.launch.KeepAliveService
import com.phonelauncher.app.launch.ServiceGameKeepAlive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class KeepAliveServiceRaceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        KeepAliveCoordinator.resetForTest()
    }

    @After fun tearDown() {
        KeepAliveCoordinator.resetForTest()
    }

    @Test
    fun stopWhileStoppedDoesNotCallStopService() {
        val keepAlive = ServiceGameKeepAlive(app)
        keepAlive.stop()
        assertNull(shadowOf(app).nextStoppedService)
    }

    @Test
    fun startThenImmediateStopCallsStartForegroundBeforeStopSelf() {
        val keepAlive = ServiceGameKeepAlive(app)
        keepAlive.start("Pack")
        val startedIntent = shadowOf(app).nextStartedService
        assertNotNull(startedIntent)

        // Immediate stop while service is still STARTING must not call context.stopService().
        keepAlive.stop()
        assertNull(shadowOf(app).nextStoppedService)

        // When onStartCommand runs, it must enter foreground first, then stopSelf(startId).
        val controller = Robolectric.buildService(KeepAliveService::class.java, startedIntent)
        val service = controller.create().get()
        service.onStartCommand(startedIntent, 0, 1)

        val shadowService = shadowOf(service)
        assertNotNull(shadowService.lastForegroundNotification)
        assertTrue(shadowService.isStoppedBySelf)
    }

    @Test
    fun startStopStartBeforeOnStartCommandKeepsServiceRunningWithLatestName() {
        val keepAlive = ServiceGameKeepAlive(app)
        keepAlive.start("First")
        val startedIntent = shadowOf(app).nextStartedService
        assertNotNull(startedIntent)

        keepAlive.stop()
        keepAlive.start("Second")
        // Still STARTING, so no second startForegroundService call is issued.
        assertNull(shadowOf(app).nextStartedService)

        val controller = Robolectric.buildService(KeepAliveService::class.java, startedIntent)
        val service = controller.create().get()
        service.onStartCommand(startedIntent, 0, 1)

        val shadowService = shadowOf(service)
        assertNotNull(shadowService.lastForegroundNotification)
        assertFalse(shadowService.isStoppedBySelf)
        assertEquals(
            app.getString(R.string.notif_playing, "Second"),
            shadowService.lastForegroundNotification.extras.getString("android.title"),
        )

        keepAlive.stop()
        assertTrue(shadowService.isStoppedBySelf)
    }

    @Test
    fun startWhileRunningUpdatesNotificationWithoutRestartingService() {
        val keepAlive = ServiceGameKeepAlive(app)
        keepAlive.start("First")
        val startedIntent = shadowOf(app).nextStartedService
        assertNotNull(startedIntent)

        val controller = Robolectric.buildService(KeepAliveService::class.java, startedIntent)
        val service = controller.create().get()
        service.onStartCommand(startedIntent, 0, 1)

        keepAlive.start("Second")
        assertNull(shadowOf(app).nextStartedService)
        assertFalse(shadowOf(service).isStoppedBySelf)

        keepAlive.stop()
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }
}
