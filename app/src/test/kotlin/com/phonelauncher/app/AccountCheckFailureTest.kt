package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.AuthError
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

/** Coming back after a long time: Play sends the player to sign in only when signing in is what helps. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountCheckFailureTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.playWhileFreshThrows(error: AuthError): Pair<FakeWorld, LaunchState> {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.accounts.freshError = error
        w.launcher.play(FakeData.FABRIC_ID)
        var waited = 0
        while (w.launcher.state.value.let { it is LaunchState.Idle || it is LaunchState.Working }) {
            advanceTimeBy(10)
            check(++waited < 10_000) { "launch never settled: ${w.launcher.state.value}" }
        }
        runCurrent()
        return w to w.launcher.state.value
    }

    @Test
    fun anExpiredSignInAsksToSignInAndNamesTheAccount() = runTest(dispatcher) {
        val (w, state) = playWhileFreshThrows(AuthError.SignInNeeded())
        assertEquals(LaunchState.NeedsSignIn(FakeData.FABRIC_ID, w.accounts.active.value!!.username), state)
        assertTrue(w.engine.launches.isEmpty())
    }

    @Test
    fun microsoftTurningTheCheckDownSaysSoInsteadOfOpeningSignIn() = runTest(dispatcher) {
        val (w, state) = playWhileFreshThrows(AuthError.Other("Minecraft sign-in failed (HTTP 503). Try again."))
        assertEquals(LaunchState.Failed(FakeData.FABRIC_ID, FailReason.ACCOUNT_CHECK_FAILED, "Minecraft sign-in failed (HTTP 503). Try again."), state)
        assertTrue(w.engine.launches.isEmpty())
    }

    @Test
    fun tooManyRequestsIsAFailureToRetryLater() = runTest(dispatcher) {
        val (_, state) = playWhileFreshThrows(AuthError.TooManyRequests())
        assertEquals(FailReason.ACCOUNT_CHECK_FAILED, (state as LaunchState.Failed).reason)
    }
}
