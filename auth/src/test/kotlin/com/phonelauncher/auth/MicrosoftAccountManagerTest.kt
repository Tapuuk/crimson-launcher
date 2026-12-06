package com.phonelauncher.auth

import com.phonelauncher.auth.FakeMicrosoft.Companion.DEVICE_PATH
import com.phonelauncher.auth.FakeMicrosoft.Companion.ENTITLED
import com.phonelauncher.auth.FakeMicrosoft.Companion.LOGIN
import com.phonelauncher.auth.FakeMicrosoft.Companion.MC
import com.phonelauncher.auth.FakeMicrosoft.Companion.NOT_ENTITLED
import com.phonelauncher.auth.FakeMicrosoft.Companion.PROFILE_404
import com.phonelauncher.auth.FakeMicrosoft.Companion.TOKEN_PATH
import com.phonelauncher.auth.FakeMicrosoft.Companion.XBL
import com.phonelauncher.auth.FakeMicrosoft.Companion.XSTS
import com.phonelauncher.auth.FakeMicrosoft.Companion.json
import com.phonelauncher.auth.FakeMicrosoft.Companion.msaToken
import com.phonelauncher.auth.FakeMicrosoft.Companion.oauthError
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.DeviceCodeState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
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

@OptIn(ExperimentalCoroutinesApi::class)
class MicrosoftAccountManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ms = FakeMicrosoft()
    private lateinit var clock: FakeClock
    private val config = MsaConfig(clientId = "client-123", redirectUri = "com.phonelauncher://auth")
    private lateinit var client: OkHttpClient
    private lateinit var dir: File

    @Before
    fun setUp() {
        client = ms.client()
        dir = tmp.newFolder("auth")
    }

    @After
    fun tearDown() = ms.shutdown()

    private fun TestScope.manager(cfg: MsaConfig = config): MicrosoftAccountManager {
        if (!::clock.isInitialized) clock = FakeClock({ testScheduler.currentTime })
        return MicrosoftAccountManager(cfg, client, newStore(dir), clock, StandardTestDispatcher(testScheduler))
    }

    private suspend fun MicrosoftAccountManager.signInViaBrowser(): Account {
        val request = beginSignIn()
        return completeSignIn("${config.redirectUri}?code=auth-code-1&state=${request.state}")
    }

    @Test
    fun fullHappyPath() = runTest {
        ms.happyPath()
        val manager = manager()

        val request = manager.beginSignIn()
        val authorize = request.authorizeUrl.toHttpUrl()
        assertEquals(LOGIN, authorize.host)
        assertEquals("/consumers/oauth2/v2.0/authorize", authorize.encodedPath)
        assertEquals("client-123", authorize.queryParameter("client_id"))
        assertEquals("code", authorize.queryParameter("response_type"))
        assertEquals("XboxLive.signin offline_access", authorize.queryParameter("scope"))
        assertEquals("S256", authorize.queryParameter("code_challenge_method"))
        assertEquals(config.redirectUri, authorize.queryParameter("redirect_uri"))
        assertEquals(request.state, authorize.queryParameter("state"))

        val account = manager.completeSignIn("com.phonelauncher://auth?code=auth-code-1&state=${request.state}")

        val token = ms.hitsTo(LOGIN, TOKEN_PATH).single().form()
        assertEquals("authorization_code", token["grant_type"])
        assertEquals("auth-code-1", token["code"])
        assertEquals("client-123", token["client_id"])
        assertEquals(config.redirectUri, token["redirect_uri"])
        assertEquals(authorize.queryParameter("code_challenge"), Pkce.challenge(token.getValue("code_verifier")))

        val xbl = Json.parseToJsonElement(ms.hitsTo(XBL, "/user/authenticate").single().body).jsonObject
        assertEquals("d=msa-access-1", xbl["Properties"]!!.jsonObject["RpsTicket"]!!.jsonPrimitive.content)
        assertEquals("http://auth.xboxlive.com", xbl["RelyingParty"]!!.jsonPrimitive.content)

        val xsts = ms.hitsTo(XSTS, "/xsts/authorize").map { Json.parseToJsonElement(it.body).jsonObject }
        assertEquals(
            setOf("rp://api.minecraftservices.com/", "http://xboxlive.com"),
            xsts.map { it["RelyingParty"]!!.jsonPrimitive.content }.toSet(),
        )
        xsts.forEach {
            assertEquals("xbl-token", it["Properties"]!!.jsonObject["UserTokens"]!!.jsonArray.single().jsonPrimitive.content)
        }

        val login = Json.parseToJsonElement(ms.hitsTo(MC, "/authentication/login_with_xbox").single().body).jsonObject
        assertEquals("XBL3.0 x=uhs123;xsts-token", login["identityToken"]!!.jsonPrimitive.content)
        assertEquals("Bearer mc-token-1", ms.hitsTo(MC, "/entitlements/mcstore").single().headers["Authorization"])
        assertEquals("Bearer mc-token-1", ms.hitsTo(MC, "/minecraft/profile").single().headers["Authorization"])

        assertEquals("Notch", account.username)
        assertEquals("069a79f444e94726a5befca90e38aaf5", account.uuid)
        assertEquals("2535400000000001", account.xuid)
        assertEquals("2535400000000001", account.id)
        assertTrue(account.ownsGame)
        assertEquals("mc-token-1", account.accessToken)
        assertEquals(clock.nowMs + 86_400_000L, account.accessTokenExpiresAtEpochMs)
        assertEquals("http://textures.minecraft.net/texture/abc", account.skinUrl)

        assertEquals(listOf(account.copy(accessToken = "")), manager.accounts.first())
        assertEquals(account.id, manager.active.value?.id)

        val onDisk = dir.walk().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }
        listOf("mc-token-1", "refresh-1", "msa-access-1").forEach { secret ->
            assertFalse("$secret stored in plain text", secret in onDisk)
        }
        assertTrue(File(dir, "accounts.json").readText().contains("Notch"))
        assertFalse(File(dir, "pending.bin").exists())

        val reloaded = manager()
        assertEquals("Notch", reloaded.accounts.first().single().username)
        assertEquals("mc-token-1", reloaded.fresh(account.id).accessToken)
    }

    @Test
    fun pendingSignInSurvivesProcessDeath() = runTest {
        ms.happyPath()
        val request = manager().beginSignIn()
        val account = manager().completeSignIn("com.phonelauncher://auth?code=c&state=${request.state}")
        assertEquals("Notch", account.username)
    }

    @Test
    fun loginWithXbox403IsAppNotApproved() = runTest {
        ms.happyPath(mcLogin = json(403, ""))
        expectError<AuthError.AppNotApproved> { manager().signInViaBrowser() }
    }

    @Test
    fun xstsErrorCodesMapToPlainErrors() = runTest {
        val cases: List<Pair<Long, (AuthError) -> Boolean>> = listOf(
            2148916233L to { e -> e is AuthError.NoXboxAccount },
            2148916238L to { e -> e is AuthError.ChildAccount },
            2148916227L to { e -> e is AuthError.Other && "banned" in e.message!! },
            2148916235L to { e -> e is AuthError.RegionUnavailable },
            2148916236L to { e -> e is AuthError.Other && "adult" in e.message!! },
            2148916237L to { e -> e is AuthError.Other && "adult" in e.message!! },
            2148916262L to { e -> e is AuthError.Other && "2148916262" in e.message!! },
        )
        for ((xErr, check) in cases) {
            ms.happyPath(
                xstsMinecraft = json(401, """{"Identity":"0","XErr":$xErr,"Message":"","Redirect":"https://start.ui.xboxlive.com/"}"""),
            )
            val error = runCatching { manager().signInViaBrowser() }.exceptionOrNull()
            assertTrue("XErr $xErr gave $error", error is AuthError && check(error))
        }
        assertTrue(ms.hitsTo(MC, "/authentication/login_with_xbox").isEmpty())
    }

    @Test
    fun noEntitlementGivesDemoAccountWithMicrosoftIdentity() = runTest {
        ms.happyPath(entitlements = json(200, NOT_ENTITLED), profile = json(404, PROFILE_404))
        val account = manager().signInViaBrowser()
        assertFalse(account.ownsGame)
        assertTrue(account.isDemo)
        assertEquals("Steve Tag", account.username)
        assertEquals("1a2b3c4d000011112222333344445555", account.uuid)
        assertEquals("2535400000000001", account.xuid)
        assertEquals("mc-token-1", account.accessToken)
    }

    @Test
    fun entitlementWithoutProfileIsNotOwned() = runTest {
        ms.happyPath(entitlements = json(200, ENTITLED), profile = json(404, PROFILE_404))
        assertFalse(manager().signInViaBrowser().ownsGame)
    }

    @Test
    fun stateMismatchIsRejectedAndRealRedirectStillWorks() = runTest {
        ms.happyPath()
        val manager = manager()
        val request = manager.beginSignIn()
        expectError<AuthError.Other> { manager.completeSignIn("com.phonelauncher://auth?code=evil&state=forged") }
        assertTrue(ms.hitsTo(LOGIN, TOKEN_PATH).isEmpty())
        manager.completeSignIn("com.phonelauncher://auth?code=good&state=${request.state}")
        assertEquals("good", ms.hitsTo(LOGIN, TOKEN_PATH).single().form()["code"])
    }

    @Test
    fun deniedConsentIsCancelled() = runTest {
        val manager = manager()
        val request = manager.beginSignIn()
        expectError<AuthError.Cancelled> {
            manager.completeSignIn("com.phonelauncher://auth?error=access_denied&error_description=no&state=${request.state}")
        }
    }

    @Test
    fun deviceCodeNeedsAnAppOfOurOwn() = runTest {
        val states = manager(MsaConfig(clientId = "")).deviceCodeSignIn().toList()
        assertTrue((states.single() as DeviceCodeState.Failed).error is AuthError.NotConfigured)
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun freshReusesValidTokenAndRefreshesNearExpiry() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()

        clock.nowMs = account.accessTokenExpiresAtEpochMs - 6 * 60_000L
        assertEquals("mc-token-1", manager.fresh(account.id).accessToken)
        assertEquals(1, ms.hitsTo(LOGIN, TOKEN_PATH).size)

        ms.on(LOGIN, TOKEN_PATH, json(200, msaToken("msa-access-2", "refresh-2")))
        ms.on(MC, "/authentication/login_with_xbox", json(200, FakeMicrosoft.MC_LOGIN_OK.replace("mc-token-1", "mc-token-2")))
        clock.nowMs = account.accessTokenExpiresAtEpochMs - 4 * 60_000L
        val refreshed = manager.fresh(account.id)
        assertEquals("mc-token-2", refreshed.accessToken)
        assertEquals(account.id, refreshed.id)
        assertEquals(clock.nowMs + 86_400_000L, refreshed.accessTokenExpiresAtEpochMs)

        val refreshCall = ms.hitsTo(LOGIN, TOKEN_PATH)[1].form()
        assertEquals("refresh_token", refreshCall["grant_type"])
        assertEquals("refresh-1", refreshCall["refresh_token"])
        assertEquals("d=msa-access-2", Json.parseToJsonElement(ms.hitsTo(XBL, "/user/authenticate")[1].body)
            .jsonObject["Properties"]!!.jsonObject["RpsTicket"]!!.jsonPrimitive.content)

        clock.nowMs = refreshed.accessTokenExpiresAtEpochMs
        manager.fresh(account.id)
        assertEquals("refresh-2", ms.hitsTo(LOGIN, TOKEN_PATH)[2].form()["refresh_token"])
        assertEquals(1, manager.accounts.first().size)
    }

    @Test
    fun expiredTokenWithoutInternetStillLaunches() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        clock.nowMs = account.accessTokenExpiresAtEpochMs + 3_600_000L
        ms.unreachableHosts += LOGIN

        val stale = manager.fresh(account.id)
        assertEquals(account.id, stale.id)
        assertEquals("mc-token-1", stale.accessToken)
        assertEquals(1, manager.accounts.first().size)
    }

    @Test
    fun serverTroubleNearExpiryKeepsTheStillValidToken() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        clock.nowMs = account.accessTokenExpiresAtEpochMs - 60_000L

        ms.on(XBL, "/user/authenticate", json(503, "<html>down</html>"))
        assertEquals("mc-token-1", manager.fresh(account.id).accessToken)

        ms.on(XBL, "/user/authenticate", json(200, FakeMicrosoft.XBL_OK))
        ms.on(MC, "/authentication/login_with_xbox", json(429, ""))
        assertEquals("mc-token-1", manager.fresh(account.id).accessToken)

        ms.on(MC, "/authentication/login_with_xbox", json(200, FakeMicrosoft.MC_LOGIN_OK.replace("mc-token-1", "mc-token-2")))
        ms.on(MC, "/entitlements/mcstore", json(200, "<html>not json</html>"))
        assertEquals("mc-token-1", manager.fresh(account.id).accessToken)

        ms.on(LOGIN, TOKEN_PATH, oauthError("invalid_grant"))
        expectError<AuthError.SignInNeeded> { manager.fresh(account.id) }
    }

    @Test
    fun serverTroubleAfterExpiryStillFails() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        clock.nowMs = account.accessTokenExpiresAtEpochMs + 1
        ms.on(MC, "/authentication/login_with_xbox", json(500, ""))
        expectError<AuthError.Other> { manager.fresh(account.id) }
    }

    @Test
    fun revokedRefreshTokenAsksToSignInAgain() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        ms.on(LOGIN, TOKEN_PATH, oauthError("invalid_grant"))
        clock.nowMs = account.accessTokenExpiresAtEpochMs
        val error = expectError<AuthError.SignInNeeded> { manager.fresh(account.id) }
        assertTrue("sign in again" in error.message!!)
    }

    @Test
    fun signingInAgainWithANewIdKeepsTheDefaultAndPlace() = runTest {
        ms.happyPath()
        val other = Account("other", "Alex", "22222222222222222222222222222222", null, true, accessTokenExpiresAtEpochMs = 0)
        val old = Account("1a2b3c4d-0000-1111-2222-333344445555", "Notch", "069a79f444e94726a5befca90e38aaf5", null, true, accessTokenExpiresAtEpochMs = 0)
        val later = Account("later", "Steve", "33333333333333333333333333333333", null, true, accessTokenExpiresAtEpochMs = 0)
        newStore(dir).writeList(AccountList(old.id, listOf(other, old, later)))
        val manager = manager()

        val account = manager.signInViaBrowser()

        assertEquals("2535400000000001", account.id)
        assertEquals(account.id, manager.active.value?.id)
        assertEquals(listOf("other", account.id, "later"), manager.accounts.first().map { it.id })
    }

    @Test
    fun signOutDeletesSecretsAndMovesActive() = runTest {
        ms.happyPath()
        val manager = manager()
        val first = manager.signInViaBrowser()
        ms.onXsts(json(200, FakeMicrosoft.XSTS_OK), json(200, FakeMicrosoft.XSTS_XBOX_OK.replace("2535400000000001", "2535400000000002")))
        ms.on(MC, "/minecraft/profile", json(200, FakeMicrosoft.PROFILE_OK.replace("069a79f444e94726a5befca90e38aaf5", "11111111111111111111111111111111")))
        val second = manager.signInViaBrowser()
        assertEquals("only the first account becomes the default", first.id, manager.active.value?.id)
        assertEquals(2, manager.accounts.first().size)

        manager.setActive(first.id)
        assertEquals(first.id, manager.active.value?.id)
        manager.signOut(first.id)
        assertEquals(second.id, manager.active.value?.id)
        assertEquals(listOf(second.id), manager.accounts.first().map { it.id })
        assertFalse(dir.listFiles()!!.any { it.name.contains(first.id) })
        expectError<AuthError.SignInNeeded> { manager.fresh(first.id) }

        manager.signOut(second.id)
        assertNull(manager.active.value)
    }

    @Test
    fun deviceCodeHandlesPendingAndSlowDown() = runTest {
        ms.happyPath()
        ms.on(
            LOGIN, DEVICE_PATH,
            json(200, """{"device_code":"dev-1","user_code":"ABCD-EFGH","verification_uri":"https://www.microsoft.com/link","expires_in":900,"interval":5,"message":"m"}"""),
        )
        ms.on(
            LOGIN, TOKEN_PATH,
            oauthError("authorization_pending"),
            oauthError("slow_down"),
            oauthError("authorization_pending"),
            json(200, msaToken("msa-access-1", "refresh-1")),
        )
        val manager = manager()
        val start = currentTime
        val startMs = clock.nowMs
        val states = manager.deviceCodeSignIn().toList()

        val code = states[0] as DeviceCodeState.Code
        assertEquals("ABCD-EFGH", code.userCode)
        assertEquals("https://www.microsoft.com/link", code.verificationUri)
        assertEquals(startMs + 900_000L, code.expiresAtEpochMs)
        assertEquals("Notch", (states[1] as DeviceCodeState.Done).account.username)
        assertEquals(2, states.size)

        assertEquals("XboxLive.signin offline_access", ms.hitsTo(LOGIN, DEVICE_PATH).single().form()["scope"])
        val polls = ms.hitsTo(LOGIN, TOKEN_PATH).map { it.form() }
        assertEquals(4, polls.size)
        polls.forEach {
            assertEquals("urn:ietf:params:oauth:grant-type:device_code", it["grant_type"])
            assertEquals("dev-1", it["device_code"])
        }
        // 5 s, 5 s, then slow_down adds 5 s to each of the last two waits.
        assertEquals(5_000L + 5_000L + 10_000L + 10_000L, currentTime - start)
    }

    @Test
    fun deviceCodeExpiredFails() = runTest {
        ms.on(
            LOGIN, DEVICE_PATH,
            json(200, """{"device_code":"dev-1","user_code":"X","verification_uri":"https://www.microsoft.com/link","expires_in":900,"interval":1}"""),
        )
        ms.on(LOGIN, TOKEN_PATH, oauthError("authorization_pending"), oauthError("expired_token"))
        val states = manager().deviceCodeSignIn().toList()
        val failed = states.last() as DeviceCodeState.Failed
        assertTrue(failed.error is AuthError.Other && "expired" in failed.error.message!!)
    }

    @Test
    fun errorRedirectWithWrongStateKeepsPendingSignIn() = runTest {
        ms.happyPath()
        val manager = manager()
        val request = manager.beginSignIn()
        expectError<AuthError.Other> {
            manager.completeSignIn("com.phonelauncher://auth?error=server_error&error_description=Call+0900-SCAM")
        }
        val forged = expectError<AuthError.Other> {
            manager.completeSignIn("com.phonelauncher://auth?error=server_error&error_description=Call+0900-SCAM&state=forged")
        }
        assertFalse("0900" in forged.message!!)
        assertTrue(ms.hits.isEmpty())
        assertEquals("Notch", manager.completeSignIn("com.phonelauncher://auth?code=good&state=${request.state}").username)
    }

    @Test
    fun errorRedirectWithRightStateShowsFixedText() = runTest {
        val manager = manager()
        val request = manager.beginSignIn()
        val error = expectError<AuthError.Other> {
            manager.completeSignIn("com.phonelauncher://auth?error=server_error&error_description=Call+0900-SCAM&state=${request.state}")
        }
        assertFalse("0900" in error.message!!)
    }

    @Test
    fun gamePassOnlyEntitlementOwnsGame() = runTest {
        ms.happyPath(entitlements = json(200, """{"items":[{"name":"product_game_pass_pc","signature":"x"}]}"""))
        assertTrue(manager().signInViaBrowser().ownsGame)
    }

    @Test
    fun refreshWithoutNewRefreshTokenKeepsOldOne() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        ms.on(LOGIN, TOKEN_PATH, json(200, msaToken("msa-access-2", null)))
        clock.nowMs = account.accessTokenExpiresAtEpochMs
        manager.fresh(account.id)
        clock.nowMs = account.accessTokenExpiresAtEpochMs + 86_400_000L
        manager.fresh(account.id)
        val refreshes = ms.hitsTo(LOGIN, TOKEN_PATH).drop(1).map { it.form()["refresh_token"] }
        assertEquals(listOf("refresh-1", "refresh-1"), refreshes)
    }

    @Test
    fun rotatedRefreshTokenIsSavedEvenIfTheChainFails() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        ms.on(LOGIN, TOKEN_PATH, json(200, msaToken("msa-access-2", "refresh-2")))
        ms.on(XBL, "/user/authenticate", json(503, ""))
        clock.nowMs = account.accessTokenExpiresAtEpochMs
        expectError<AuthError.Other> { manager.fresh(account.id) }
        ms.on(XBL, "/user/authenticate", json(200, FakeMicrosoft.XBL_OK))
        manager.fresh(account.id)
        assertEquals("refresh-2", ms.hitsTo(LOGIN, TOKEN_PATH).last().form()["refresh_token"])
    }

    @Test
    fun ioFailureIsNetworkError() = runTest {
        ms.happyPath()
        ms.unreachableHosts += XBL
        expectError<AuthError.Network> { manager().signInViaBrowser() }
    }

    @Test
    fun malformedJsonIsOtherError() = runTest {
        ms.happyPath()
        ms.on(XBL, "/user/authenticate", json(200, "<html>not json</html>"))
        val error = expectError<AuthError.Other> { manager().signInViaBrowser() }
        assertTrue(XBL in error.message!!)
    }

    @Test
    fun xboxLiveErrorStatusIsOtherError() = runTest {
        ms.happyPath()
        ms.on(XBL, "/user/authenticate", json(400, ""))
        val error = expectError<AuthError.Other> { manager().signInViaBrowser() }
        assertTrue("HTTP 400" in error.message!!)
        assertTrue(ms.hitsTo(XSTS, "/xsts/authorize").isEmpty())
    }

    @Test
    fun undecryptableSecretsMeanSignedOut() = runTest {
        ms.happyPath()
        val manager = manager()
        val account = manager.signInViaBrowser()
        dir.listFiles()!!.single { it.name.startsWith("secrets-") }.writeBytes("garbage".toByteArray())
        val error = expectError<AuthError.SignInNeeded> { manager.fresh(account.id) }
        assertTrue("sign in" in error.message!!)
        assertTrue(manager.accounts.first().isEmpty())
        assertNull(manager.active.value)
    }

    @Test
    fun corruptAccountListIsPreservedAndReported() = runTest {
        File(dir, "accounts.json").writeText("{not json")
        val manager = manager()
        assertTrue(manager.accounts.first().isEmpty())
        assertEquals("{not json", File(dir, "accounts.json.corrupt").readText())
        val error = expectError<AuthError.Other> { manager.fresh("anything") }
        assertTrue("damaged" in error.message!!)
    }

    @Test
    fun freshOfUnknownAccountDoesNotNeedClientId() = runTest {
        val error = expectError<AuthError.SignInNeeded> { manager(MsaConfig(clientId = "")).fresh("missing") }
        assertTrue("isn't signed in" in error.message!!)
    }

    @Test
    fun deviceCodeExpiresLocally() = runTest {
        ms.on(
            LOGIN, DEVICE_PATH,
            json(200, """{"device_code":"dev-1","user_code":"X","verification_uri":"https://www.microsoft.com/link","expires_in":12,"interval":5}"""),
        )
        ms.on(LOGIN, TOKEN_PATH, oauthError("authorization_pending"))
        val states = manager().deviceCodeSignIn().toList()
        val failed = states.last() as DeviceCodeState.Failed
        assertTrue(failed.error is AuthError.Other && "expired" in failed.error.message!!)
        assertEquals(2, ms.hitsTo(LOGIN, TOKEN_PATH).size)
    }

    @Test
    fun secretsAreRedactedInToString() {
        val texts = listOf(
            AccountSecrets("refresh-x", "mc-x", 1L).toString(),
            PendingSignIn("state-x", "verifier-x", 1L).toString(),
            MsaToken("access-x", "refresh-x").toString(),
            MinecraftLoginResponse("user", "mc-x").toString(),
        )
        texts.forEach { text -> listOf("refresh-x", "mc-x", "state-x", "verifier-x", "access-x").forEach { assertFalse(it in text) } }
    }

    private suspend inline fun <reified T : AuthError> expectError(block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: AuthError) {
            if (e is T) return e
            fail("Expected ${T::class.simpleName}, got ${e::class.simpleName}: ${e.message}")
        }
        fail("Expected ${T::class.simpleName}, nothing was thrown")
        throw AssertionError()
    }
}
