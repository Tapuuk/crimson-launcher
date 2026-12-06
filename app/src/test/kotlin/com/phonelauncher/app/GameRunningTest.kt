package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GameRunningTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).also {
        it.accounts.seed(signedIn = true, offlineUnlocked = true)
    }

    private suspend fun refused(w: FakeWorld, id: String) =
        (runCatching { w.edits.edit(id) { } }.exceptionOrNull() as? InstanceBusyException)?.gameRunning == true

    @Test
    fun aGameProcessLeftFromAKilledLauncherCountsAsRunning() = runTest(dispatcher) {
        val w = world()
        w.gameProcessAlive = true
        assertTrue(w.launcher.isRunning(FakeData.FABRIC_ID))
        assertTrue(refused(w, FakeData.FABRIC_ID))
        w.gameProcessAlive = false
        assertFalse(w.launcher.isRunning(FakeData.FABRIC_ID))
        assertEquals(1, w.edits.edit(FakeData.FABRIC_ID) { 1 })
    }

    @Test
    fun aRunningGameRefusesWorkOnItsOwnInstanceOnly() = runTest(dispatcher) {
        val w = world()
        w.launcher.play(FakeData.FABRIC_ID)
        assertTrue(w.launcher.isRunning(FakeData.FABRIC_ID))
        assertTrue(refused(w, FakeData.FABRIC_ID))
        assertFalse(refused(w, "another-instance"))
        w.launcher.cancel()
    }

    @Test
    fun playWaitsForWorldWorkToFinish() = runTest(dispatcher) {
        val w = world()
        val release = CompletableDeferred<Unit>()
        val work = backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { release.await() } }
        runCurrent()
        w.launcher.play(FakeData.FABRIC_ID)
        assertTrue(w.launcher.isRunning(FakeData.FABRIC_ID))
        advanceTimeBy(5_000)
        assertTrue(w.engine.launches.isEmpty())
        release.complete(Unit)
        work.join()
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.Failed) advanceTimeBy(10)
        assertEquals(1, w.engine.launches.size)
        w.launcher.cancel()
    }
}
