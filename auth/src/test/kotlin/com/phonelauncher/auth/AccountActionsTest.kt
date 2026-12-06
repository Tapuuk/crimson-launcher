package com.phonelauncher.auth

import com.phonelauncher.auth.FakeMicrosoft.Companion.LOGIN
import com.phonelauncher.auth.FakeMicrosoft.Companion.MC
import com.phonelauncher.auth.FakeMicrosoft.Companion.TOKEN_PATH
import com.phonelauncher.auth.FakeMicrosoft.Companion.json
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Responses below are recorded from api.minecraftservices.com with the tokens and ids replaced. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AccountActionsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ms = FakeMicrosoft()
    private val config = MsaConfig(clientId = "client-123", redirectUri = "com.phonelauncher://auth")
    private lateinit var client: OkHttpClient
    private lateinit var dir: File

    @Before
    fun setUp() {
        client = ms.client()
        dir = tmp.newFolder("auth")
    }

    @After fun tearDown() = ms.shutdown()

    private fun TestScope.manager() =
        MicrosoftAccountManager(config, client, newStore(dir), FakeClock({ testScheduler.currentTime }), StandardTestDispatcher(testScheduler))

    private suspend fun MicrosoftAccountManager.signIn(): Account {
        ms.happyPath(profile = json(200, PROFILE))
        val request = beginSignIn()
        return completeSignIn("${config.redirectUri}?code=auth-code-1&state=${request.state}")
    }

    @Test
    fun skinsReadTheActiveSkinVariantAndCapes() = runTest {
        val m = manager()
        val account = m.signIn()
        val skins = m.skins(account.id)
        assertEquals("http://textures.minecraft.net/texture/$SKIN_CLASSIC", skins.skinUrl)
        assertEquals(SkinVariant.CLASSIC, skins.variant)
        assertEquals(listOf("Migrator", "Vanilla"), skins.capes.map { it.name })
        assertEquals(CAPE_MIGRATOR, skins.activeCapeId)
    }

    @Test
    fun uploadSendsASlimMultipartAndKeepsTheNewSkinUrl() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/skins", json(200, PROFILE_SLIM))
        val skins = m.uploadSkin(account.id, skinPng(64, 64), SkinVariant.SLIM)

        val hit = ms.hitsTo(MC, "/minecraft/profile/skins").single()
        assertEquals("POST", hit.method)
        assertEquals("Bearer mc-token-1", hit.headers["Authorization"])
        assertTrue(hit.headers["Content-Type"]!!.startsWith("multipart/form-data"))
        assertTrue(Regex("""name="variant"\s+(Content-Length: \d+\s+)?slim""").containsMatchIn(hit.body))
        assertTrue("""filename="skin.png"""" in hit.body)
        assertEquals(SkinVariant.SLIM, skins.variant)
        assertEquals("http://textures.minecraft.net/texture/$SKIN_SLIM", m.accounts.first().single().skinUrl)
    }

    @Test
    fun uploadRefusesAFileThatIsNotASkinWithoutCallingMinecraft() = runTest {
        val m = manager()
        val account = m.signIn()
        listOf(skinPng(128, 128), skinPng(64, 48), "not a png".toByteArray(), ByteArray(0)).forEach { bytes ->
            try {
                m.uploadSkin(account.id, bytes, SkinVariant.CLASSIC)
                fail("expected AuthError")
            } catch (e: AuthError.Other) {
                assertEquals("Pick a 64×64 or 64×32 PNG skin.", e.message)
            }
        }
        assertTrue(ms.hitsTo(MC, "/minecraft/profile/skins").isEmpty())
        m.uploadSkin(account.id, skinPng(64, 32).also { ms.on(MC, "/minecraft/profile/skins", json(200, PROFILE)) }, SkinVariant.CLASSIC)
        assertTrue("""name="variant"""" in ms.hitsTo(MC, "/minecraft/profile/skins").single().body)
    }

    @Test
    fun rejectedSkinShowsPlainText() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/skins", json(400, SKIN_REJECTED))
        try {
            m.uploadSkin(account.id, skinPng(64, 64), SkinVariant.CLASSIC)
            fail("expected AuthError")
        } catch (e: AuthError.Other) {
            assertEquals("Minecraft didn't accept this skin. Use a 64×64 or 64×32 PNG.", e.message)
        }
    }

    @Test
    fun resetDeletesTheActiveSkinAndForgetsItsUrl() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/skins/active", json(200, PROFILE_NO_SKIN))
        val skins = m.resetSkin(account.id)

        val hit = ms.hitsTo(MC, "/minecraft/profile/skins/active").single()
        assertEquals("DELETE", hit.method)
        assertEquals("Bearer mc-token-1", hit.headers["Authorization"])
        assertNull(skins.skinUrl)
        assertNull(m.accounts.first().single().skinUrl)
    }

    @Test
    fun aRefusedTokenIsRenewedOnceAndTheCallRetried() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/authentication/login_with_xbox", json(200, FakeMicrosoft.MC_LOGIN_OK.replace("mc-token-1", "mc-token-2")))
        ms.on(MC, "/minecraft/profile/skins", json(401, "{}"), json(200, PROFILE_SLIM))
        assertEquals(SkinVariant.SLIM, m.uploadSkin(account.id, skinPng(64, 64), SkinVariant.SLIM).variant)
        val tokens = ms.hitsTo(MC, "/minecraft/profile/skins").map { it.headers["Authorization"] }
        assertEquals(listOf("Bearer mc-token-1", "Bearer mc-token-2"), tokens)
    }

    @Test
    fun aTokenRefusedTwiceAsksToSignInAgain() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/skins/active", json(401, "{}"))
        try {
            m.resetSkin(account.id)
            fail("expected AuthError")
        } catch (e: AuthError.Other) {
            assertEquals("Your sign-in has expired. Refresh the account and try again.", e.message)
        }
        assertEquals(2, ms.hitsTo(MC, "/minecraft/profile/skins/active").size)
    }

    @Test
    fun tooManyRequestsHasItsOwnError() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/capes/active", json(429, "{}"))
        assertTrue(runCatching { m.setCape(account.id, null) }.exceptionOrNull() is AuthError.TooManyRequests)
        ms.on(MC, "/minecraft/profile", json(429, "{}"))
        assertTrue(runCatching { m.skins(account.id) }.exceptionOrNull() is AuthError.TooManyRequests)
    }

    @Test
    fun noDefaultIsKeptAcrossARestartUntilOneIsSet() = runTest {
        val m = manager()
        val account = m.signIn()
        m.clearDefault()
        assertNull(m.active.value)
        val reopened = manager()
        assertEquals(listOf(account.id), reopened.accounts.first().map { it.id })
        assertNull(reopened.active.value)
        reopened.createOffline("Alex")
        assertNull("adding an account keeps no default", reopened.active.value)
        reopened.signOut(account.id)
        assertNull("an offline player isn't promoted", reopened.active.value)
        reopened.signIn()
        assertNull("Alex was still there, so signing in again sets no default", reopened.active.value)
        reopened.setActive(account.id)
        assertEquals(account.id, reopened.active.value?.id)
    }

    @Test
    fun capeIsShownByIdAndHiddenWithDelete() = runTest {
        val m = manager()
        val account = m.signIn()
        ms.on(MC, "/minecraft/profile/capes/active", json(200, PROFILE_VANILLA_CAPE))
        assertEquals(CAPE_VANILLA, m.setCape(account.id, CAPE_VANILLA).activeCapeId)
        ms.on(MC, "/minecraft/profile/capes/active", json(200, PROFILE_NO_CAPE))
        assertNull(m.setCape(account.id, null).activeCapeId)

        val (put, delete) = ms.hitsTo(MC, "/minecraft/profile/capes/active")
        assertEquals("PUT", put.method)
        assertEquals("""{"capeId":"$CAPE_VANILLA"}""", put.body)
        assertEquals("DELETE", delete.method)
        assertEquals("Bearer mc-token-1", delete.headers["Authorization"])
    }

    @Test
    fun offlinePlayersHaveNoSkinsOnTheServer() = runTest {
        val m = manager()
        m.signIn()
        val offline = m.createOffline("Alex_1")
        try {
            m.skins(offline.id)
            fail("expected AuthError")
        } catch (e: AuthError.Other) {
            assertEquals("Offline players have no skin on Minecraft's servers.", e.message)
        }
    }

    @Test
    fun moveReordersClampsAndPersists() = runTest {
        val m = manager()
        val ms1 = m.signIn()
        val a = m.createOffline("Alex_1")
        val b = m.createOffline("Bob_2")
        m.setActive(b.id)
        m.move(b.id, -1)
        assertEquals(listOf(ms1.id, b.id, a.id), m.accounts.first().map { it.id })
        m.move(b.id, -5)
        assertEquals(listOf(b.id, ms1.id, a.id), m.accounts.first().map { it.id })
        m.move(b.id, 9)
        assertEquals(listOf(ms1.id, a.id, b.id), m.accounts.first().map { it.id })
        assertEquals("moving keeps the default", b.id, m.active.value?.id)
        assertEquals(listOf(ms1.id, a.id, b.id), manager().accounts.first().map { it.id })
    }

    @Test
    fun refreshGetsANewTokenEvenWhileTheOldOneIsValid() = runTest {
        val m = manager()
        val account = m.signIn()
        val before = ms.hitsTo(LOGIN, TOKEN_PATH).size
        m.fresh(account.id)
        assertEquals("fresh reuses a valid token", before, ms.hitsTo(LOGIN, TOKEN_PATH).size)
        m.refresh(account.id)
        val refresh = ms.hitsTo(LOGIN, TOKEN_PATH).last().form()
        assertEquals(before + 1, ms.hitsTo(LOGIN, TOKEN_PATH).size)
        assertEquals("refresh_token", refresh["grant_type"])
        assertEquals("refresh-1", refresh["refresh_token"])
    }

    private fun skinPng(width: Int, height: Int): ByteArray {
        fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + int(13) + "IHDR".toByteArray() + int(width) + int(height) +
            byteArrayOf(8, 6, 0, 0, 0) + ByteArray(40)
    }

    private companion object {
        const val SKIN_CLASSIC = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b"
        const val SKIN_SLIM = "3b60a1f6d562f52aaebbf1434f1de147933a3affe0e764fa49ea057536623cd3"
        const val CAPE_MIGRATOR = "1981aad3-73c4-4e3d-b3a5-8a3e9a4b7a11"
        const val CAPE_VANILLA = "6a1b3a52-5d1e-4c7c-9f80-4f3cfa5c7f22"

        private fun profile(skin: String, variant: String, activeCape: String?) =
            """{"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch",""" +
                """"skins":[{"id":"6a6e65e5-76dd-4c3c-a625-162924514568","state":"ACTIVE",""" +
                """"url":"http://textures.minecraft.net/texture/$skin","textureKey":"$skin","variant":"$variant"}],""" +
                """"capes":[{"id":"$CAPE_MIGRATOR","state":"${if (activeCape == CAPE_MIGRATOR) "ACTIVE" else "INACTIVE"}",""" +
                """"url":"http://textures.minecraft.net/texture/2340c0e03dd24a11b15a8b33c2a7e9e32abb2051b2481d0ba7defd635ca7a933","alias":"Migrator"},""" +
                """{"id":"$CAPE_VANILLA","state":"${if (activeCape == CAPE_VANILLA) "ACTIVE" else "INACTIVE"}",""" +
                """"url":"http://textures.minecraft.net/texture/f9a76537647989f9a0b6d001e320dac591c359e9e61a31f4ce11c88f207f0ad4","alias":"Vanilla"}],""" +
                """"profileActions":{}}"""

        val PROFILE = profile(SKIN_CLASSIC, "CLASSIC", CAPE_MIGRATOR)
        val PROFILE_SLIM = profile(SKIN_SLIM, "SLIM", CAPE_MIGRATOR)
        val PROFILE_VANILLA_CAPE = profile(SKIN_CLASSIC, "CLASSIC", CAPE_VANILLA)
        val PROFILE_NO_CAPE = profile(SKIN_CLASSIC, "CLASSIC", null)
        /** Written by hand, not recorded: a profile with no custom skin left. */
        const val PROFILE_NO_SKIN = """{"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch","skins":[],"capes":[],"profileActions":{}}"""
        const val SKIN_REJECTED =
            """{"path":"/minecraft/profile/skins","errorType":"BAD_REQUEST","error":"InvalidSkinException","errorMessage":"Invalid skin image","developerMessage":"Invalid skin image"}"""
    }
}
