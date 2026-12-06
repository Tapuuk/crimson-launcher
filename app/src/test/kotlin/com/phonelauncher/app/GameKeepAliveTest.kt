package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.GameKeepAlive
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.keepAliveName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GameKeepAliveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class Recorder : GameKeepAlive {
        val events = mutableListOf<String>()
        override fun start(instanceName: String) { events += "start:$instanceName" }
        override fun stop() { events += "stop" }
    }

    @Test
    fun onlyLaunchingAndRunningStatesKeepTheLauncherAlive() {
        val id = "i"
        assertNull(LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.WAITING_FOR_CHANGE).keepAliveName())
        assertNull(LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.CHECKING_ACCOUNT).keepAliveName())
        assertNull(LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.PICKING_SETTINGS).keepAliveName())
        assertEquals("Pack", LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.STARTING).keepAliveName())
        assertEquals("Pack", LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.WAITING_FOR_PICTURE).keepAliveName())
        assertEquals("Pack", LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.UPDATING_MODS).keepAliveName())
        assertEquals("Pack", LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.TURNING_OFF_MODS).keepAliveName())
        assertEquals("Pack", LaunchState.Working(id, "Pack", com.phonelauncher.app.launch.LaunchStep.RAISING_MEMORY).keepAliveName())
        assertEquals("Pack", LaunchState.Playing(id, "Pack").keepAliveName())
        assertEquals("Pack", LaunchState.NoPicture(id, "Pack", com.phonelauncher.core.model.RendererId.MOBILEGLUES, null).keepAliveName())
        assertEquals("Pack", LaunchState.Hung(id, "Pack", com.phonelauncher.app.launch.HangKind.FROZEN).keepAliveName())
        assertNull(LaunchState.Idle.keepAliveName())
        assertNull(LaunchState.Crashed(id, "dir").keepAliveName())
        assertNull(LaunchState.Failed(id, com.phonelauncher.app.launch.FailReason.NO_INSTANCE).keepAliveName())
        assertNull(LaunchState.NeedsSignIn(id).keepAliveName())
    }

    @Test
    fun theServiceRunsFromPlayUntilTheGameIsStopped() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.timing.scale = 1.0
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val keepAlive = Recorder()
        val launcher = LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, w.engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe },
            backgroundScope, dispatcher, keepAlive = keepAlive,
        )
        runCurrent()
        assertEquals(listOf("stop"), keepAlive.events)

        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(1_000)
        val name = (launcher.state.value as LaunchState.Working).instanceName
        assertNotNull(name)
        assertEquals("start:$name", keepAlive.events.last())
        advanceTimeBy(30_000)
        assertEquals(1, keepAlive.events.count { it == "start:$name" })
        assertEquals("start:$name", keepAlive.events.last())

        launcher.cancel()
        advanceTimeBy(10_000)
        assertEquals(LaunchState.Idle, launcher.state.value)
        assertEquals("stop", keepAlive.events.last())
    }
}
