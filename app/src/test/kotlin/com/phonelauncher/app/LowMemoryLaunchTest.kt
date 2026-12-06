package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.MemoryShortfall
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A pack that needs more memory than the phone can give stops before the game starts, and Play anyway starts it. */
@OptIn(ExperimentalCoroutinesApi::class)
class LowMemoryLaunchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun TestScope.settle(w: FakeWorld) {
        var waited = 0
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.LowMemory) {
            advanceTimeBy(10)
            check(++waited < 10_000) { "launch never settled: ${w.launcher.state.value}" }
        }
        runCurrent()
    }

    @Test
    fun aPackAboveTheCeilingAsksBeforeStartingAndPlayAnywayStartsIt() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val shortfall = MemoryShortfall(3606, 1728)
        w.memoryShortfall = shortfall

        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        val ask = w.launcher.state.value as LaunchState.LowMemory
        assertEquals(shortfall, ask.shortfall)
        assertEquals(FakeData.FABRIC_ID, ask.instanceId)
        assertTrue("nothing starts while the question is open", w.engine.launches.isEmpty())

        w.launcher.consume()
        w.launcher.play(ask.instanceId, ask.accountId, ask.quickPlay, acceptLowMemory = true)
        settle(w)
        assertEquals(1, w.engine.launches.size)
        w.launcher.cancel()
    }

    @Test
    fun cancelLeavesTheGameUnstarted() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.memoryShortfall = MemoryShortfall(3606, 1728)

        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        w.launcher.consume()
        runCurrent()
        assertEquals(LaunchState.Idle, w.launcher.state.value)
        assertTrue(w.engine.launches.isEmpty())
    }

    @Test
    fun aPackThatFitsStartsWithoutAsking() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)

        w.launcher.play(FakeData.FABRIC_ID)
        settle(w)
        assertEquals(1, w.engine.launches.size)
        w.launcher.cancel()
    }
}
