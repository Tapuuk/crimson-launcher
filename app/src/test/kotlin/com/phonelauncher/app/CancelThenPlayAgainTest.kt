package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeCrashDoctor
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeGameHandle
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CancelThenPlayAgainTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** The first game crashes and is cancelled while its log is read; Play is pressed again before that read ends. */
    @Test
    fun aCancelledLaunchThatEndsLateLeavesTheNewLaunchAlone() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val readDone = CompletableDeferred<Unit>()
        var launches = 0
        val handles = mutableListOf<FakeGameHandle>()
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
                val handle = FakeGameHandle(session.dir)
                session.attach(handle)
                handles += handle
                val crashes = ++launches == 1
                handle.job = backgroundScope.launch {
                    handle.set(GameState.Running(System.nanoTime()))
                    if (crashes) {
                        delay(100)
                        handle.exit(ExitInfo(null, 1, ExitReason.JAVA_CRASH, System.currentTimeMillis(), "boom"))
                    }
                }
                return handle
            }
        }
        val doctor = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis {
                readDone.await()
                return FakeCrashDoctor.rendererCrash()
            }
        }
        val launcher = LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, doctor, { w.phoneSafe },
            backgroundScope, dispatcher,
        )

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(5_000)
        launcher.cancel()
        assertEquals(LaunchState.Idle, launcher.state.value)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(1_000)
        readDone.complete(Unit)
        advanceTimeBy(5_000)

        assertEquals(2, launches)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertTrue(launcher.isRunning(FakeData.FABRIC_ID))
        assertEquals(FakeData.FABRIC_ID, File(w.paths.root, "running-game").readText())
        assertTrue(handles[1].state.value is GameState.Running)
        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(1_000)
        assertNull(launcher.closeAsk.value)
        // The late first launch must not have dropped the second game's handle.
        launcher.tryNextMode()
        advanceTimeBy(1_000)
        assertTrue(handles[1].state.value is GameState.Exited)
        launcher.cancel()
    }
}
