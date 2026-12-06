package com.phonelauncher.app.security

import android.content.Intent
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.ui.nav.AppViewModel
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Optional
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AuthRedirectIntentTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class Counting(inner: AccountManager) : AccountManager by inner {
        val redirects = mutableListOf<String>()
        override suspend fun completeSignIn(redirect: String): Account {
            redirects += redirect
            throw IllegalStateException("not expected")
        }
    }

    @Test
    fun anotherAppCannotHandTheLauncherASignInRedirect() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val accounts = Counting(w.accounts)
        val browser = BrowserSignIn(accounts, backgroundScope)
        browser.expect()
        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, GameFilesChanges(RuntimeEnvironment.getApplication()), Optional.empty(), Provider { error("not used") },
            PlayTimeCredits(w.instances, w.sessions), Provider { w.ops }, backgroundScope, dispatcher,
        )
        val app = AppViewModel(w.settings, startup, w.paths, w.launcher, Optional.empty(), dispatcher)

        for (redirect in listOf(
            "https://login.live.com/oauth20_desktop.srf?code=M.attacker",
            "https://login.live.com/oauth20_desktop.srf?error=access_denied",
        )) {
            app.handleExternal(Intent("com.phonelauncher.action.AUTH_REDIRECT").putExtra("redirect", redirect))
        }
        runCurrent()

        assertEquals(emptyList<String>(), accounts.redirects)
        assertEquals(BrowserSignIn.State.Idle, browser.state.value)
    }
}
