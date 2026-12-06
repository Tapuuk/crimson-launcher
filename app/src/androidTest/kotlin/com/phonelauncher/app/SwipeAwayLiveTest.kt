package com.phonelauncher.app

import android.app.ActivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.game.GameActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Live: removing the game's task, as a swipe in Recents does, ends the game instead of leaving it running unseen. Needs `-e liveNetwork true`. */
@RunWith(AndroidJUnit4::class)
class SwipeAwayLiveTest {
    private val live = LivePlay()
    private val graph = live.graph

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun swipingTheGameAwayStopsIt() = runBlocking {
        val instance = live.installed("Vanilla 1.21.4 live", "1.21.4", Loader.VANILLA)
        live.play(instance, "swipe-before")
        val launcher = graph.launcher()
        val tasks = live.context.getSystemService(ActivityManager::class.java).appTasks.filter {
            val info = it.taskInfo ?: return@filter false
            (info.baseIntent?.component ?: info.baseActivity)?.className == GameActivity::class.java.name
        }
        assertTrue("no game task", tasks.isNotEmpty())
        tasks.forEach { it.finishAndRemoveTask() }
        withTimeout(30_000) { launcher.state.first { it !is LaunchState.Playing } }
        val exit = withTimeout(60_000) {
            var newest = graph.sessions().sessions(instance.id).first().maxBy { it.startedAtEpochMs }
            while (newest.exit == null) {
                delay(500)
                newest = graph.sessions().sessions(instance.id).first().maxBy { it.startedAtEpochMs }
            }
            newest.exit
        }
        assertEquals(ExitReason.USER_STOPPED, exit?.reason)
    }
}
