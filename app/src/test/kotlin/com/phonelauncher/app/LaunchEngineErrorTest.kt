package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.NoMatchingRuntimeException
import com.phonelauncher.core.model.ProfileMismatchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LaunchEngineErrorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun noRuntimeFailsTheLaunch() = runTest(dispatcher) {
        assertEquals(LaunchState.Failed(FakeData.FABRIC_ID, FailReason.NO_RUNTIME, "21"), failWith(NoMatchingRuntimeException(21, listOf(17))))
    }

    @Test
    fun mismatchedFilesFailTheLaunch() = runTest(dispatcher) {
        val state = failWith(ProfileMismatchException("1.20.1", Loader.FORGE))
        assertEquals(FailReason.FILES_OUT_OF_STEP, (state as LaunchState.Failed).reason)
    }

    @Test
    fun otherPreparationErrorsFailTheLaunch() = runTest(dispatcher) {
        assertEquals(LaunchState.Failed(FakeData.FABRIC_ID, FailReason.ENGINE_ERROR, "disk full"), failWith(java.io.IOException("disk full")))
    }

    private suspend fun TestScope.failWith(error: Exception): LaunchState {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        var launches = 0
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
                launches++
                throw error
            }
        }
        val launcher = LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe },
            backgroundScope, dispatcher,
        )
        val lastPlayed = w.instances.get(FakeData.FABRIC_ID)!!.lastPlayedEpochMs
        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(10_000)
        assertEquals(1, launches)
        assertFalse(File(w.paths.root, "running-game").exists())
        assertEquals(lastPlayed, w.instances.get(FakeData.FABRIC_ID)!!.lastPlayedEpochMs)
        return launcher.state.value
    }
}
