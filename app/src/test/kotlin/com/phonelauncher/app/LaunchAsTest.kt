package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.ServerAddress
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LaunchAsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun offline(name: String) = Account("offline-$name", name, "0".repeat(32), null, true, accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)

    private fun TestScope.started(w: FakeWorld) {
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.NeedsSignIn) advanceTimeBy(10)
        runCurrent()
    }

    @Test
    fun playsAsTheChosenAccountAndJoinsTheGivenServer() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val main = w.accounts.active.value!!
        w.accounts.add(offline("Pocket"))
        w.accounts.setActive(main.id)

        val server = QuickPlay.Server(ServerAddress("127.0.0.1", 25599).toString())
        w.launcher.play(FakeData.FABRIC_ID, accountId = "offline-Pocket", quickPlay = server)
        started(w)

        val (instance, account) = w.engine.launches.single()
        assertEquals("Pocket", account.username)
        assertEquals(server, instance.settings.joinOnLaunch)
        assertEquals(main.id, w.accounts.active.value?.id)
        w.launcher.cancel()
    }

    @Test
    fun plainPlayUsesTheActiveAccountAndTheSavedJoin() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.launcher.play(FakeData.FABRIC_ID)
        started(w)

        val (instance, account) = w.engine.launches.single()
        assertEquals(w.accounts.active.value?.id, account.id)
        assertNull(instance.settings.joinOnLaunch)
        w.launcher.cancel()
    }

    @Test
    fun offlinePlayerIsRefusedWhileOfflineIsLocked() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        w.accounts.add(offline("Pocket"))
        w.launcher.play(FakeData.FABRIC_ID, accountId = "offline-Pocket")
        started(w)

        assertTrue(w.launcher.state.value is LaunchState.NeedsSignIn)
        assertTrue(w.engine.launches.isEmpty())
    }
}
