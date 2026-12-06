package com.phonelauncher.auth

import com.phonelauncher.auth.FakeMicrosoft.Companion.LOGIN
import com.phonelauncher.auth.FakeMicrosoft.Companion.TOKEN_PATH
import com.phonelauncher.auth.FakeMicrosoft.Companion.msaToken
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

/** Real threads: the refresh has to be on the wire while the account is removed. */
class RemovedWhileRefreshingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ms = FakeMicrosoft()
    private val config = MsaConfig(clientId = "client-123", redirectUri = "com.phonelauncher://auth")

    @After fun tearDown() = ms.shutdown()

    @Test
    fun anAccountRemovedWhileItsTokenRefreshesStaysRemoved() = runBlocking {
        ms.happyPath()
        val client = ms.client()
        val store = newStore(tmp.newFolder("auth"))
        val clock = FakeClock({ 0L })
        val manager = MicrosoftAccountManager(config, client, store, clock, Dispatchers.IO)
        val request = manager.beginSignIn()
        val account = manager.completeSignIn("${config.redirectUri}?code=c&state=${request.state}")

        ms.on(LOGIN, TOKEN_PATH, MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
            .body(msaToken("msa-access-2", "refresh-2")).headersDelay(1, TimeUnit.SECONDS).build())
        clock.nowMs = account.accessTokenExpiresAtEpochMs
        val play = async(Dispatchers.IO) { runCatching { manager.fresh(account.id) } }
        while (ms.hitsTo(LOGIN, TOKEN_PATH).size < 2) delay(10)
        manager.signOut(account.id)

        val result = play.await()
        assertTrue("$result", result.exceptionOrNull() is AuthError)
        assertEquals(emptyList<String>(), manager.accounts.first().map { it.id })
        assertNull(manager.active.value)
        assertNull("the removed account's sign-in stays deleted", store.readSecrets(account.id))
    }

    @Test
    fun cancelledRefreshRacingSignOutDoesNotPersistRefreshToken() = runBlocking {
        ms.happyPath()
        val client = ms.client()
        val store = newStore(tmp.newFolder("auth-cancel"))
        val clock = FakeClock({ 0L })
        val manager = MicrosoftAccountManager(config, client, store, clock, Dispatchers.IO)
        val request = manager.beginSignIn()
        val account = manager.completeSignIn("${config.redirectUri}?code=c&state=${request.state}")

        ms.on(LOGIN, TOKEN_PATH, MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
            .body(msaToken("msa-access-2", "refresh-2")).headersDelay(500, TimeUnit.MILLISECONDS).build())
        clock.nowMs = account.accessTokenExpiresAtEpochMs
        val play = async(Dispatchers.IO) { manager.fresh(account.id) }
        while (ms.hitsTo(LOGIN, TOKEN_PATH).size < 2) delay(10)

        manager.signOut(account.id)
        play.cancel()
        runCatching { play.await() }

        assertEquals(emptyList<String>(), manager.accounts.first().map { it.id })
        assertNull(manager.active.value)
        assertNull("cancelled refresh must not resurrect deleted secrets", store.readSecrets(account.id))
    }
}
