package com.phonelauncher.auth

import com.phonelauncher.auth.FakeMicrosoft.Companion.NOT_ENTITLED
import com.phonelauncher.auth.FakeMicrosoft.Companion.json
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
class OfflineAccountsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ms = FakeMicrosoft()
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

    private fun TestScope.manager(cfg: MsaConfig = config) = MicrosoftAccountManager(
        cfg, client, newStore(dir), FakeClock({ testScheduler.currentTime }), StandardTestDispatcher(testScheduler),
    )

    private suspend fun MicrosoftAccountManager.signInViaBrowser(): Account {
        val request = beginSignIn()
        return completeSignIn("${config.redirectUri}?code=auth-code-1&state=${request.state}")
    }

    private suspend fun TestScope.unlockedManager(): MicrosoftAccountManager {
        ms.happyPath()
        return manager().also { it.signInViaBrowser() }
    }

    @Test
    fun offlineUuidMatchesTheGame() {
        assertEquals("b50ad385829d3141a2167e7d7539ba7f", offlineUuid("Notch"))
        assertEquals(
            java.util.UUID.nameUUIDFromBytes("OfflinePlayer:Steve".toByteArray()).toString().replace("-", ""),
            offlineUuid("Steve"),
        )
    }

    @Test
    fun nameValidation() = runTest {
        val manager = unlockedManager()
        listOf("abc", "Notch", "a_b_9", "ABCDEFGHIJKLMNOP", "___").forEach { name ->
            assertEquals(name, manager.createOffline(name).username)
        }
        listOf("", "ab", "ABCDEFGHIJKLMNOPQ", "bad name", "a-b", "émile", "abc\n", "abc!", "名前名前").forEach { name ->
            expectError<AuthError.InvalidOfflineName> { manager.createOffline(name) }
        }
    }

    @Test
    fun invalidNameIsReportedEvenWhenLocked() = runTest {
        expectError<AuthError.InvalidOfflineName> { manager().createOffline("x") }
    }

    @Test
    fun lockedBeforeAnOwnedSignIn() = runTest {
        val manager = manager()
        assertFalse(manager.offlineUnlocked.first())
        expectError<AuthError.OfflineLocked> { manager.createOffline("Steve") }
        assertTrue(manager.accounts.first().isEmpty())
        assertTrue(ms.hits.isEmpty())
    }

    @Test
    fun ownedSignInUnlocksAndTheFlowReEmits() = runTest {
        ms.happyPath()
        val manager = manager()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { manager.offlineUnlocked.toList(seen) }
        runCurrent()
        assertEquals(listOf(false), seen)

        manager.signInViaBrowser()
        runCurrent()
        assertEquals(listOf(false, true), seen)
        assertEquals("Steve", manager.createOffline("Steve").username)
    }

    @Test
    fun demoSignInDoesNotUnlock() = runTest {
        ms.happyPath(entitlements = json(200, NOT_ENTITLED))
        val manager = manager()
        assertFalse(manager.signInViaBrowser().ownsGame)
        assertFalse(manager.offlineUnlocked.first())
        expectError<AuthError.OfflineLocked> { manager.createOffline("Steve") }
        assertFalse(manager().offlineUnlocked.first())
    }

    @Test
    fun staysUnlockedAfterTheOwnerSignsOut() = runTest {
        val manager = unlockedManager()
        val owner = manager.accounts.first().single()
        manager.signOut(owner.id)
        assertTrue(manager.accounts.first().isEmpty())
        assertTrue(manager.offlineUnlocked.first())

        val reloaded = manager()
        assertTrue(reloaded.offlineUnlocked.first())
        assertEquals("Steve", reloaded.createOffline("Steve").username)
    }

    @Test
    fun ownedAccountSavedBeforeTheFlagCountsAsUnlocked() = runTest {
        unlockedManager()
        assertTrue(File(dir, "flags.json").delete())
        val manager = manager()
        assertTrue(manager.offlineUnlocked.first())
        assertTrue(File(dir, "flags.json").exists())
    }

    @Test
    fun damagedAccountListKeepsTheUnlock() = runTest {
        unlockedManager()
        File(dir, "accounts.json").writeText("{not json")
        val manager = manager()
        assertTrue(manager.accounts.first().isEmpty())
        assertTrue(manager.offlineUnlocked.first())
    }

    @Test
    fun createdAccountShape() = runTest {
        val manager = unlockedManager()
        val account = manager.createOffline("Notch")
        assertEquals("offline:b50ad385829d3141a2167e7d7539ba7f", account.id)
        assertEquals("Notch", account.username)
        assertEquals("b50ad385829d3141a2167e7d7539ba7f", account.uuid)
        assertEquals(AccountType.OFFLINE, account.type)
        assertTrue(account.isOffline)
        assertFalse(account.isDemo)
        assertFalse(account.ownsGame)
        assertNull(account.xuid)
        assertNull(account.skinUrl)
        assertEquals("0", account.accessToken)
        assertEquals(Long.MAX_VALUE, account.accessTokenExpiresAtEpochMs)
        assertEquals("an offline player never becomes the default by itself", manager.accounts.first().first().id, manager.active.value?.id)
        assertEquals(2, manager.accounts.first().size)
        assertFalse(File(dir, "secrets-offline_b50ad385829d3141a2167e7d7539ba7f.bin").exists())
        assertEquals(1, dir.listFiles()!!.count { it.name.startsWith("secrets-") })
    }

    @Test
    fun recreatingAnExistingNameReturnsTheSameAccount() = runTest {
        val manager = unlockedManager()
        val first = manager.createOffline("Steve")
        manager.createOffline("Alex")
        val again = manager.createOffline("Steve")
        assertEquals(first, again)
        assertEquals(listOf("Notch", "Steve", "Alex"), manager.accounts.first().map { it.username })
        assertTrue(manager.createOffline("steve").id != first.id)
    }

    @Test
    fun freshOfOfflineNeedsNoNetworkOrClientId() = runTest {
        val created = unlockedManager().createOffline("Steve")
        val hitsBefore = ms.hits.size
        ms.unreachableHosts += setOf(FakeMicrosoft.LOGIN, FakeMicrosoft.XBL, FakeMicrosoft.XSTS, FakeMicrosoft.MC)

        val fresh = manager(MsaConfig(clientId = "")).fresh(created.id)
        assertEquals(created, fresh)
        assertEquals("0", fresh.accessToken)
        assertEquals(hitsBefore, ms.hits.size)
    }

    @Test
    fun offlineAccountsPersistAcrossANewStore() = runTest {
        val created = unlockedManager().createOffline("Steve")
        val reloaded = manager()
        val stored = reloaded.accounts.first().single { it.isOffline }
        assertEquals(created.copy(accessToken = ""), stored)
        assertEquals(reloaded.accounts.first().single { !it.isOffline }.id, reloaded.active.value?.id)
        assertTrue(reloaded.offlineUnlocked.first())
    }

    @Test
    fun setActiveAndSignOutWorkForOffline() = runTest {
        val manager = unlockedManager()
        val owner = manager.accounts.first().single()
        val steve = manager.createOffline("Steve")
        manager.setActive(owner.id)
        assertEquals(owner.id, manager.active.value?.id)
        manager.setActive(steve.id)
        assertEquals(steve.id, manager.active.value?.id)

        manager.signOut(steve.id)
        assertEquals(listOf(owner.id), manager.accounts.first().map { it.id })
        assertEquals(owner.id, manager.active.value?.id)
        assertEquals(listOf(owner.id), manager().accounts.first().map { it.id })
    }

    @Test
    fun microsoftSignInKeepsAnOfflinePlayerWithTheSameName() = runTest {
        val manager = unlockedManager()
        val offline = manager.createOffline("Notch")
        manager.signInViaBrowser()
        assertEquals(
            setOf("2535400000000001", offline.id),
            manager.accounts.first().map { it.id }.toSet(),
        )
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
