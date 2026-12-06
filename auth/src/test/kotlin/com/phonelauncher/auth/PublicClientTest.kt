package com.phonelauncher.auth

import com.phonelauncher.auth.FakeMicrosoft.Companion.LIVE
import com.phonelauncher.auth.FakeMicrosoft.Companion.LIVE_TOKEN_PATH
import com.phonelauncher.auth.FakeMicrosoft.Companion.MC
import com.phonelauncher.auth.FakeMicrosoft.Companion.NOT_ENTITLED
import com.phonelauncher.auth.FakeMicrosoft.Companion.PROFILE_404
import com.phonelauncher.auth.FakeMicrosoft.Companion.XBL
import com.phonelauncher.auth.FakeMicrosoft.Companion.json
import com.phonelauncher.auth.FakeMicrosoft.Companion.msaToken
import com.phonelauncher.auth.FakeMicrosoft.Companion.oauthError
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Sign-in with the official launcher's public client: no client ID of ours, the page in a WebView. */
@OptIn(ExperimentalCoroutinesApi::class)
class PublicClientTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ms = FakeMicrosoft()
    private lateinit var clock: FakeClock
    private val config = MsaConfig(clientId = "", redirectUri = "com.phonelauncher://auth")
    private lateinit var dir: File
    private lateinit var client: okhttp3.OkHttpClient
    private val redirect = "https://login.live.com/oauth20_desktop.srf"

    @Before
    fun setUp() {
        client = ms.client()
        dir = tmp.newFolder("auth")
        ms.happyPath()
        ms.on(LIVE, LIVE_TOKEN_PATH, json(200, msaToken("live-access-1", "live-refresh-1")))
    }

    @After
    fun tearDown() = ms.shutdown()

    private fun TestScope.manager(cfg: MsaConfig = config): MicrosoftAccountManager {
        if (!::clock.isInitialized) clock = FakeClock({ testScheduler.currentTime })
        return MicrosoftAccountManager(cfg, client, newStore(dir), clock, StandardTestDispatcher(testScheduler))
    }

    private suspend fun MicrosoftAccountManager.signIn(): Account {
        beginSignIn()
        return completeSignIn("$redirect?code=M.C507_BAY.2.U.live-code")
    }

    private suspend inline fun <reified T : AuthError> expectError(block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: AuthError) {
            if (e is T) return e
            fail("Expected ${T::class.simpleName} but got $e")
        }
        fail("Expected ${T::class.simpleName}")
        error("unreachable")
    }

    @Test
    fun aBlankClientIdSelectsThePublicClient() {
        assertTrue(MsaConfig("").usesPublicClient)
        assertTrue(MsaConfig("  ").usesPublicClient)
        assertEquals("00000000402b5328", MsaConfig("").effectiveClientId)
        assertEquals(redirect, MsaConfig("").effectiveRedirectUri)
        assertEquals("login.live.com", MsaConfig("").redirectHost)

        val own = MsaConfig("client-123", "com.phonelauncher://auth")
        assertFalse(own.usesPublicClient)
        assertEquals("client-123", own.effectiveClientId)
        assertEquals("com.phonelauncher://auth", own.effectiveRedirectUri)
        assertEquals("com.phonelauncher", own.redirectScheme)
    }

    @Test
    fun theSignInPageIsLiveComsAuthorizePageForThePublicClient() = runTest {
        val request = manager().beginSignIn()
        assertTrue(request.inApp)
        assertEquals(redirect, request.redirectUri)
        val url = request.authorizeUrl.toHttpUrl()
        assertEquals("login.live.com", url.host)
        assertEquals("/oauth20_authorize.srf", url.encodedPath)
        assertEquals("00000000402b5328", url.queryParameter("client_id"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertEquals("service::user.auth.xboxlive.com::MBI_SSL", url.queryParameter("scope"))
        assertEquals("select_account", url.queryParameter("prompt"))
        assertNull(url.queryParameter("code_challenge"))
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun anOwnClientIdKeepsTheCustomTabFlow() = runTest {
        val request = manager(MsaConfig("client-123", "com.phonelauncher://auth")).beginSignIn()
        assertFalse(request.inApp)
        val url = request.authorizeUrl.toHttpUrl()
        assertEquals("login.microsoftonline.com", url.host)
        assertEquals("client-123", url.queryParameter("client_id"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
    }

    @Test
    fun theCodeIsExchangedAtLiveComAndTheTicketIsTheRawToken() = runTest {
        val account = manager().signIn()

        val exchange = ms.hitsTo(LIVE, LIVE_TOKEN_PATH).single()
        assertEquals("POST", exchange.method)
        assertEquals(
            mapOf(
                "client_id" to "00000000402b5328",
                "code" to "M.C507_BAY.2.U.live-code",
                "grant_type" to "authorization_code",
                "redirect_uri" to redirect,
                "scope" to "service::user.auth.xboxlive.com::MBI_SSL",
            ),
            exchange.form(),
        )
        val xbl = Json.parseToJsonElement(ms.hitsTo(XBL, "/user/authenticate").single().body).jsonObject
        assertEquals("live-access-1", xbl["Properties"]!!.jsonObject["RpsTicket"]!!.jsonPrimitive.content)
        assertEquals("Notch", account.username)
        assertTrue(account.ownsGame)
        assertEquals("mc-token-1", account.accessToken)
        assertTrue(ms.hitsTo(FakeMicrosoft.LOGIN, FakeMicrosoft.TOKEN_PATH).isEmpty())
    }

    @Test
    fun refreshingUsesTheSameEndpointAndOnlyTheRefreshToken() = runTest {
        val manager = manager()
        val account = manager.signIn()
        ms.on(LIVE, LIVE_TOKEN_PATH, json(200, msaToken("live-access-2", "live-refresh-2")))
        manager.refresh(account.id)

        val refresh = ms.hitsTo(LIVE, LIVE_TOKEN_PATH)[1].form()
        assertEquals(
            mapOf(
                "client_id" to "00000000402b5328",
                "grant_type" to "refresh_token",
                "refresh_token" to "live-refresh-1",
                "scope" to "service::user.auth.xboxlive.com::MBI_SSL",
            ),
            refresh,
        )
        val second = Json.parseToJsonElement(ms.hitsTo(XBL, "/user/authenticate")[1].body).jsonObject
        assertEquals("live-access-2", second["Properties"]!!.jsonObject["RpsTicket"]!!.jsonPrimitive.content)
    }

    @Test
    fun aRejectedRefreshTokenAsksToSignInAgain() = runTest {
        val manager = manager()
        val account = manager.signIn()
        ms.on(LIVE, LIVE_TOKEN_PATH, oauthError("invalid_grant"))
        expectError<AuthError.SignInNeeded> { manager.refresh(account.id) }
    }

    @Test
    fun theRedirectCarriesNoStateAndStillNeedsASignInInProgress() = runTest {
        expectError<AuthError.Other> { manager().completeSignIn("$redirect?code=c") }
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun aDeniedRedirectIsCancelled() = runTest {
        val manager = manager()
        manager.beginSignIn()
        expectError<AuthError.Cancelled> {
            manager.completeSignIn("$redirect?error=access_denied&error_description=The%20user%20has%20denied%20access")
        }
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun anyOtherRedirectErrorIsPlainFailure() = runTest {
        val manager = manager()
        manager.beginSignIn()
        expectError<AuthError.Other> { manager.completeSignIn("$redirect?error=server_error&error_description=boom") }
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun aRedirectWithoutACodeIsRefused() = runTest {
        val manager = manager()
        manager.beginSignIn()
        expectError<AuthError.Other> { manager.completeSignIn(redirect) }
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun onlyTheLiveRedirectPageCounts() = runTest {
        val manager = manager()
        manager.beginSignIn()
        listOf(
            "com.phonelauncher://auth?code=evil",
            "http://login.live.com/oauth20_desktop.srf?code=evil",
            "https://evil.example/oauth20_desktop.srf?code=evil",
            "https://login.live.com/other?code=evil",
            "not a url",
        ).forEach { wrong -> expectError<AuthError.Other> { manager.completeSignIn(wrong) } }
        assertTrue(ms.hits.isEmpty())
        assertEquals("Notch", manager.completeSignIn("$redirect?code=good").username)
    }

    @Test
    fun tokenExchangeFailureIsAnErrorNotACrash() = runTest {
        ms.on(LIVE, LIVE_TOKEN_PATH, oauthError("invalid_grant"))
        expectError<AuthError.SignInNeeded> { manager().signIn() }
    }

    @Test
    fun xboxAndMinecraftErrorsMapToClearErrors() = runTest {
        val cases: List<Pair<Long, (AuthError) -> Boolean>> = listOf(
            2148916233L to { e -> e is AuthError.NoXboxAccount },
            2148916238L to { e -> e is AuthError.ChildAccount },
            2148916235L to { e -> e is AuthError.RegionUnavailable },
        )
        for ((xErr, check) in cases) {
            ms.happyPath(xstsMinecraft = json(401, """{"Identity":"0","XErr":$xErr,"Message":"","Redirect":""}"""))
            ms.on(LIVE, LIVE_TOKEN_PATH, json(200, msaToken("live-access-1", "live-refresh-1")))
            val error = runCatching { manager().signIn() }.exceptionOrNull()
            assertTrue("XErr $xErr gave $error", error is AuthError && check(error))
        }
    }

    @Test
    fun anAccountWithoutTheGameSignsInAsDemo() = runTest {
        ms.happyPath(entitlements = json(200, NOT_ENTITLED), profile = json(404, PROFILE_404))
        ms.on(LIVE, LIVE_TOKEN_PATH, json(200, msaToken("live-access-1", "live-refresh-1")))
        val account = manager().signIn()
        assertFalse(account.ownsGame)
        assertTrue(account.isDemo)
        assertEquals("mc-token-1", account.accessToken)
        assertTrue(ms.hitsTo(MC, "/entitlements/mcstore").isNotEmpty())
    }

    @Test
    fun tokensAreEncryptedOnDisk() = runTest {
        manager().signIn()
        val onDisk = dir.walk().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }
        listOf("live-access-1", "live-refresh-1", "mc-token-1", "live-code").forEach { secret ->
            assertFalse("$secret stored in plain text", secret in onDisk)
        }
    }
}
