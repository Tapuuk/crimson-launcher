package com.phonelauncher.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Clock
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AuthStoreDeviceTest {
    private val alias = "auth.test.${UUID.randomUUID()}"
    private val dir = File(
        InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
        "auth-test-${UUID.randomUUID()}",
    )

    @After
    fun cleanUp() {
        deleteKeystoreAlias(alias)
        dir.deleteRecursively()
    }

    private fun store() = AuthStore(dir, KeystoreSecretCipher(alias))

    @Test
    fun secretsSurviveANewStoreAndCipher() = runTest {
        store().writeSecrets(ACCOUNT.id, SECRETS)
        store().writePending(PENDING)

        assertEquals(SECRETS, store().readSecrets(ACCOUNT.id))
        assertEquals(PENDING, store().readPending())
        val onDisk = dir.listFiles()!!.joinToString { it.readText(Charsets.ISO_8859_1) }
        listOf("refresh-secret", "mc-secret", "verifier-secret").forEach { assertFalse(it in onDisk) }
    }

    @Test
    fun deletedKeyReadsAsMissing() = runTest {
        store().writeSecrets(ACCOUNT.id, SECRETS)
        store().writePending(PENDING)
        deleteKeystoreAlias(alias)
        assertNull(store().readSecrets(ACCOUNT.id))
        assertNull(store().readPending())
    }

    @Test
    fun deletedKeyMeansSignedOut() = runTest {
        store().writeList(AccountList(ACCOUNT.id, listOf(ACCOUNT)))
        store().writeSecrets(ACCOUNT.id, SECRETS)
        deleteKeystoreAlias(alias)

        val manager = MicrosoftAccountManager(
            MsaConfig("client-123"), OkHttpClient(), store(), Clock.systemUTC(), StandardTestDispatcher(testScheduler),
        )
        assertEquals(listOf(ACCOUNT.id), manager.accounts.first().map { it.id })
        try {
            manager.fresh(ACCOUNT.id)
            fail("fresh() should ask to sign in again")
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!, "sign in" in e.message!!)
        }
        assertTrue(manager.accounts.first().isEmpty())
        assertNull(manager.active.value)
        assertFalse(dir.listFiles()!!.any { it.name.startsWith("secrets-") })
    }

    @Test
    fun offlinePlayerWorksWithoutNetworkOrClientId() = runTest {
        val noNetwork = OkHttpClient.Builder()
            .addInterceptor { throw java.io.IOException("no network in this test") }
            .build()
        fun manager() = MicrosoftAccountManager(
            MsaConfig(""), noNetwork, store(), Clock.systemUTC(), StandardTestDispatcher(testScheduler),
        )
        try {
            manager().createOffline("Steve")
            fail("offline players should start locked")
        } catch (e: AuthError.OfflineLocked) {
        }
        store().writeFlags(AuthFlags(offlineUnlocked = true))

        val created = manager().createOffline("Steve")
        assertEquals(UUID.nameUUIDFromBytes("OfflinePlayer:Steve".toByteArray()).toString().replace("-", ""), created.uuid)

        val reloaded = manager()
        assertTrue(reloaded.offlineUnlocked.first())
        assertEquals(listOf(created.id), reloaded.accounts.first().map { it.id })
        val fresh = reloaded.fresh(created.id)
        assertEquals("0", fresh.accessToken)
        assertEquals(Long.MAX_VALUE, fresh.accessTokenExpiresAtEpochMs)
        assertFalse(dir.listFiles()!!.any { it.name.startsWith("secrets-") })
    }

    companion object {
        val ACCOUNT = Account(
            id = "2535400000000001",
            username = "Notch",
            uuid = "069a79f444e94726a5befca90e38aaf5",
            xuid = "2535400000000001",
            ownsGame = true,
            accessTokenExpiresAtEpochMs = Long.MAX_VALUE,
        )
        internal val SECRETS = AccountSecrets("refresh-secret", "mc-secret", Long.MAX_VALUE)
        internal val PENDING = PendingSignIn("state-secret", "verifier-secret", 1L)
    }
}
