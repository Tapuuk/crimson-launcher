package com.phonelauncher.app.ui.firstrun

import androidx.lifecycle.ViewModelStore
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FirstRunSignInTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** Holds each token exchange until the test lets it finish, so a sign-in can be caught while completing. */
    private class Gated(private val inner: AccountManager) : AccountManager by inner {
        var gate = CompletableDeferred<Unit>()
        var calls = 0
        override suspend fun completeSignIn(redirect: String): Account {
            calls++
            gate.await()
            return inner.completeSignIn(redirect)
        }
    }

    private class FailingOnce(private val inner: SettingsRepository) : SettingsRepository by inner {
        var fail = true
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            if (fail) {
                fail = false
                throw IOException("disk full")
            }
            inner.update(transform)
        }
    }

    /** Stands in for the app scope; unlike backgroundScope, advanceUntilIdle runs its work. */
    private val app = CoroutineScope(dispatcher + SupervisorJob())

    @After fun stopApp() = app.cancel()

    private inner class Setup(scope: TestScope) {
        val world = FakeWorld(tmp.root, scope.backgroundScope, dispatcher)
        val accounts = Gated(world.accounts)
        val browser = BrowserSignIn(accounts, app)
        fun vm(settings: SettingsRepository = world.settings) =
            FirstRunViewModel(world.accounts, world.profiler, world.autoSetup, world.heap, settings, browser, world.firstRunProgress, dispatcher)
    }

    private fun TestScope.count(vm: FirstRunViewModel): IntArray {
        val n = IntArray(1)
        app.launch { vm.signedIn.collect { n[0]++ } }
        return n
    }

    private fun clear(vm: FirstRunViewModel) = ViewModelStore().apply { put("sign-in", vm) }.clear()

    @Test
    fun backWhileCompletingDoesNotCloseALaterSignIn() = runTest(dispatcher) {
        val s = Setup(this)
        val first = s.vm()
        advanceUntilIdle()
        first.signIn()
        advanceUntilIdle()
        s.browser.complete("app://auth?code=a&state=s")
        advanceUntilIdle()
        assertEquals(SignInStep.Completing, first.state.value.signIn)

        clear(first)
        s.accounts.gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(BrowserSignIn.State.Idle, s.browser.state.value)

        val later = s.vm()
        val signedIn = count(later)
        advanceUntilIdle()
        assertEquals(0, signedIn[0])
        assertEquals(SignInStep.Idle, later.state.value.signIn)

        later.signIn()
        advanceUntilIdle()
        s.browser.complete("app://auth?code=b&state=t")
        advanceUntilIdle()
        assertEquals(1, signedIn[0])
        assertEquals(SignInStep.Idle, later.state.value.signIn)
    }

    @Test
    fun aRedirectAfterCancelIsIgnored() = runTest(dispatcher) {
        val s = Setup(this)
        s.accounts.gate.complete(Unit)
        val vm = s.vm()
        val signedIn = count(vm)
        advanceUntilIdle()
        vm.signIn()
        advanceUntilIdle()
        vm.cancelSignIn()
        s.browser.complete("app://auth?code=a&state=s")
        advanceUntilIdle()
        assertEquals(0, s.accounts.calls)
        assertEquals(0, signedIn[0])
        assertEquals(SignInStep.Idle, vm.state.value.signIn)
        assertEquals(BrowserSignIn.State.Idle, s.browser.state.value)
    }

    @Test
    fun cancelWhileCompletingDropsTheResult() = runTest(dispatcher) {
        val s = Setup(this)
        val vm = s.vm()
        val signedIn = count(vm)
        advanceUntilIdle()
        vm.signIn()
        advanceUntilIdle()
        s.browser.complete("app://auth?code=a&state=s")
        advanceUntilIdle()
        assertEquals(SignInStep.Completing, vm.state.value.signIn)

        vm.cancelSignIn()
        s.accounts.gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, signedIn[0])
        assertEquals(SignInStep.Idle, vm.state.value.signIn)
        assertEquals(BrowserSignIn.State.Idle, s.browser.state.value)
    }

    @Test
    fun rotatingWhileCompletingStillSignsIn() = runTest(dispatcher) {
        val s = Setup(this)
        val vm = s.vm()
        advanceUntilIdle()
        vm.signIn()
        advanceUntilIdle()
        s.browser.complete("app://auth?code=a&state=s")
        advanceUntilIdle()
        assertEquals(SignInStep.Completing, vm.state.value.signIn)

        val oldScreen = launch { vm.signedIn.collect { } }
        advanceUntilIdle()
        oldScreen.cancel()
        s.accounts.gate.complete(Unit)
        advanceUntilIdle()

        val newScreen = count(vm)
        advanceUntilIdle()
        assertEquals(1, newScreen[0])
        assertEquals(SignInStep.Idle, vm.state.value.signIn)
        assertEquals(BrowserSignIn.State.Idle, s.browser.state.value)
    }

    @Test
    fun aRedirectFromBeforeTheAppWasKilledStillSignsIn() = runTest(dispatcher) {
        val s = Setup(this)
        s.accounts.gate.complete(Unit)
        s.browser.complete("app://auth?code=a&state=s")
        val vm = s.vm()
        val signedIn = count(vm)
        advanceUntilIdle()
        assertEquals(1, signedIn[0])
        assertEquals(BrowserSignIn.State.Idle, s.browser.state.value)
    }

    @Test
    fun finishTellsWhicheverScreenIsShowing() = runTest(dispatcher) {
        val s = Setup(this)
        val vm = s.vm()
        advanceUntilIdle()
        vm.finish()
        vm.finish()
        advanceUntilIdle()
        assertTrue(s.world.settings.settings.first().firstRunDone)

        var done = 0
        app.launch { vm.finished.collect { done++ } }
        advanceUntilIdle()
        assertEquals(1, done)
    }

    @Test
    fun finishCanBeRetriedAfterAFailedSave() = runTest(dispatcher) {
        val s = Setup(this)
        val settings = FailingOnce(s.world.settings)
        val vm = s.vm(settings)
        var done = 0
        app.launch { vm.finished.collect { done++ } }
        advanceUntilIdle()
        vm.finish()
        advanceUntilIdle()
        assertEquals(0, done)
        assertFalse(s.world.settings.settings.first().firstRunDone)

        vm.finish()
        advanceUntilIdle()
        assertEquals(1, done)
        assertTrue(s.world.settings.settings.first().firstRunDone)
    }
}
