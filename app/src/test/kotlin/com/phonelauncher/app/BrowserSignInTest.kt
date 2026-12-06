package com.phonelauncher.app

import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.fake.FakeAccountManager
import com.phonelauncher.app.fake.FakeTiming
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserSignInTest {
    /** Signs in once per pending request, like the real manager; a second redirect finds nothing pending. */
    private class OnePending(private val inner: AccountManager) : AccountManager by inner {
        var pending = true
        var calls = 0
        override suspend fun completeSignIn(redirect: String): Account {
            calls++
            if (!pending) throw AuthError.Other("timed out")
            pending = false
            return inner.completeSignIn(redirect)
        }
    }

    @Test
    fun aLaterRedirectDoesNotUndoASignIn() = runTest(StandardTestDispatcher()) {
        val accounts = OnePending(FakeAccountManager(FakeTiming().apply { scale = 0.0 }))
        val scope = TestScope(testScheduler)
        val browser = BrowserSignIn(accounts, scope)
        browser.complete("app://auth?code=a&state=s")
        scope.advanceUntilIdle()
        assertEquals(BrowserSignIn.State.Done(BrowserSignIn.COLD_START), browser.state.value)

        browser.complete("app://auth?code=a&state=s")
        scope.advanceUntilIdle()
        assertEquals(BrowserSignIn.State.Done(BrowserSignIn.COLD_START), browser.state.value)
        assertEquals(1, accounts.calls)

        browser.expect()
        browser.complete("app://auth?code=b&state=t")
        scope.advanceUntilIdle()
        assertTrue(browser.state.value is BrowserSignIn.State.Failed)
    }
}
