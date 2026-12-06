package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeGameHandle
import com.phonelauncher.app.launch.HangKind
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HangThenFirstFrameTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A game that loads without logging, so the hang prompt shows, then draws, then freezes. */
    @Test
    fun aGameThatDrawsWhileTheHangPromptShowsIsStillWatchedForAFreeze() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        lateinit var handle: FakeGameHandle
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
                handle = FakeGameHandle(session.dir)
                session.attach(handle)
                handle.set(GameState.Running(null))
                return handle
            }
        }
        val launcher = LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe },
            backgroundScope, dispatcher,
        ).apply {
            firstFrameTimeoutMs = 60 * 60_000L
            hangPollMs = 1_000
            hangLoadingQuietMs = 5_000
            hangFrozenMs = 30_000
        }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(10_000)
        assertEquals(HangKind.QUIET_WHILE_LOADING, (launcher.state.value as LaunchState.Hung).kind)

        handle.set(GameState.Running(System.nanoTime()))
        advanceTimeBy(500)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)

        advanceTimeBy(LaunchController.LOADING_WINDOW_MS + 60_000)
        val frozen = launcher.state.value
        assertTrue(frozen.toString(), frozen is LaunchState.Hung && frozen.kind == HangKind.FROZEN)
        launcher.cancel()
    }
}
