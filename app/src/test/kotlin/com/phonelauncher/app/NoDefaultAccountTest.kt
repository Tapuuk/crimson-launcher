package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.instance.LaunchAsViewModel
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.ServerAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Prism's "no default account": Play asks who plays, and the launch and the Launch as menu pick from the same accounts. */
@OptIn(ExperimentalCoroutinesApi::class)
class NoDefaultAccountTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun offline(name: String) =
        Account("offline-$name", name, "0".repeat(32), null, true, accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)

    /** A Microsoft account without the game, which doesn't unlock offline play. */
    private val demo = Account("ms-demo", "Demo_Player", "1".repeat(32), "x", ownsGame = false, accessTokenExpiresAtEpochMs = Long.MAX_VALUE)

    private fun TestScope.settle(w: FakeWorld) {
        var waited = 0
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.NeedsSignIn && w.launcher.state.value !is LaunchState.ChooseAccount) {
            advanceTimeBy(10)
            check(++waited < 10_000) { "launch never settled: ${w.launcher.state.value}" }
        }
        runCurrent()
    }

    @Test
    fun withNoDefaultPlayAsksAndThePickedAccountPlaysWithTheSameJoin() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val main = w.accounts.active.value!!
        w.accounts.add(offline("Pocket"))
        w.accounts.clearDefault()
        assertNull(w.accounts.active.value)

        val server = QuickPlay.Server(ServerAddress("127.0.0.1", 25599).toString())
        w.launcher.play(FakeData.FABRIC_ID, quickPlay = server)
        settle(w)
        val ask = w.launcher.state.value as LaunchState.ChooseAccount
        assertEquals(listOf(main.id, "offline-Pocket"), ask.accounts.map { it.id })
        assertTrue(w.engine.launches.isEmpty())

        w.launcher.consume()
        w.launcher.play(ask.instanceId, "offline-Pocket", ask.quickPlay)
        settle(w)
        val (instance, account) = w.engine.launches.single()
        assertEquals("Pocket", account.username)
        assertEquals(server, instance.settings.joinOnLaunch)
        assertNull("picking for one launch doesn't make a default", w.accounts.active.value)
        w.launcher.cancel()
    }

    @Test
    fun anInstancesPlayAsStillPlaysWithoutAsking() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.accounts.add(offline("Pocket"))
        w.accounts.clearDefault()
        val stored = w.instances.get(FakeData.FABRIC_ID)!!
        w.instances.update(stored.copy(settings = stored.settings.copy(accountId = "offline-Pocket")))

        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        assertEquals("Pocket", w.engine.launches.single().second.username)
        w.launcher.cancel()
    }

    @Test
    fun withNoAccountsAtAllPlayStillAsksToSignIn() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        assertEquals(LaunchState.NeedsSignIn(FakeData.FABRIC_ID), w.launcher.state.value)
    }

    @Test
    fun aLockedOfflinePlayerIsLeftOutTheSameWayTheLaunchAsMenuLeavesItOut() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        w.accounts.add(offline("Pocket"))
        w.accounts.add(demo)
        val menu = LaunchAsViewModel(w.accounts, w.launcher)
        backgroundScope.launch { menu.state.collect {} }

        val stored = w.instances.get(FakeData.FABRIC_ID)!!
        w.instances.update(stored.copy(settings = stored.settings.copy(accountId = "offline-Pocket")))
        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        assertEquals("a Play as naming a locked offline player asks to sign in", LaunchState.NeedsSignIn(FakeData.FABRIC_ID), w.launcher.state.value)
        assertTrue("nothing launched", w.engine.launches.isEmpty())
        w.launcher.consume()
        w.instances.update(stored)

        w.accounts.clearDefault()
        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        val ask = w.launcher.state.value as LaunchState.ChooseAccount
        assertEquals(menu.state.value.accounts, ask.accounts)
        assertEquals(listOf(demo.id), ask.accounts.map { it.id })
    }

    @Test
    fun downloadsStayAllowedWithNoDefault() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.accounts.clearDefault()
        assertTrue(w.gate.allowed.first())
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        w.accounts.add(offline("Pocket"))
        w.accounts.clearDefault()
        assertEquals("a locked offline player alone still can't download", false, w.gate.allowed.first())
    }
}
