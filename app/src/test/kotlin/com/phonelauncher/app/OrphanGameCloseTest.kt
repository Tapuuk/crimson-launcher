package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.GameResumer
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A game left running in `:game` after Android killed the launcher, and Play pressed while a launch prepares. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrphanGameCloseTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun offline(name: String) =
        Account("offline-$name", name, "0".repeat(32), null, true, accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)

    private fun orphan(w: FakeWorld, instanceId: String) {
        File(w.paths.root, "running-game").writeText(instanceId)
        w.gameProcessAlive = true
    }

    private fun TestScope.settle(w: FakeWorld) {
        var waited = 0
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.ChooseAccount && w.launcher.state.value !is LaunchState.Failed) {
            advanceTimeBy(10)
            check(++waited < 10_000) { "launch never settled: ${w.launcher.state.value}" }
        }
        runCurrent()
    }

    @Test
    fun closingAnOrphanedGameStopsItBeforeTheLaunchCanStopEarly() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.accounts.add(offline("Pocket"))
        w.accounts.clearDefault()
        orphan(w, FakeData.FABRIC_ID)

        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(FakeData.FORGE_OLD_ID, w.launcher.closeAsk.value?.instanceId)
        w.launcher.closeRunningGame()
        settle(w)

        val ask = w.launcher.state.value as LaunchState.ChooseAccount
        assertTrue(w.engine.launches.isEmpty())
        assertEquals(1, w.gameProcessKills)
        assertFalse(w.gameProcessAlive)
        assertFalse(File(w.paths.root, "running-game").exists())
        assertFalse(w.launcher.isRunning(FakeData.FABRIC_ID))

        w.launcher.consume()
        w.launcher.play(ask.instanceId, "offline-Pocket", ask.quickPlay)
        settle(w)
        assertNull("the follow-up Play must not ask to close a game again", w.launcher.closeAsk.value)
        assertEquals(1, w.engine.launches.size)
        w.launcher.cancel()
    }

    @Test
    fun editsRefuseTheOrphanedInstanceWhileAnotherLaunchHoldsTheLauncher() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        orphan(w, FakeData.FABRIC_ID)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        assertTrue(w.launcher.busy)
        val refused = runCatching { w.edits.edit(FakeData.FABRIC_ID) { } }.exceptionOrNull() as? InstanceBusyException
        assertTrue(refused?.gameRunning == true)
        runCurrent()
        w.launcher.keepRunningGame()
    }

    @Test
    fun playingAgainWhileStillPreparingDoesNotBringBackAnOldGameTask() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.timing.scale = 1.0
        w.gameTaskLive = true
        w.launcher.play(FakeData.FABRIC_ID)
        assertTrue(w.launcher.busy)
        w.launcher.play(FakeData.FABRIC_ID)
        assertFalse(w.launcher.resumeIfRunning(FakeData.FABRIC_ID))
        assertEquals(0, w.resumes)
        assertNull(w.launcher.closeAsk.value)

        var waited = 0
        while (w.launcher.state.value !is LaunchState.Playing) {
            advanceTimeBy(10)
            check(++waited < 10_000) { "never played: ${w.launcher.state.value}" }
        }
        w.launcher.play(FakeData.FABRIC_ID)
        assertEquals(1, w.resumes)
        assertTrue(w.launcher.resumeIfRunning(FakeData.FABRIC_ID))
        w.launcher.cancel()
    }

    @Test
    fun onlyARunningGameTaskIsBroughtBack() {
        assertTrue(GameResumer.isLiveGameTask(GameResumer.GAME_ACTIVITY, running = true))
        assertFalse(GameResumer.isLiveGameTask(GameResumer.GAME_ACTIVITY, running = false))
        assertFalse(GameResumer.isLiveGameTask("com.phonelauncher.app.MainActivity", running = true))
        assertFalse(GameResumer.isLiveGameTask(null, running = true))
    }
}
