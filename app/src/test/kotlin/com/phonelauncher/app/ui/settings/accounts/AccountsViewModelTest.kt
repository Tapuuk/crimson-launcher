package com.phonelauncher.app.ui.settings.accounts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.SignInRequest
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountsViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(accounts: FailingAccounts): Pair<AccountsViewModel, List<AccountsEvent>> {
        val vm = AccountsViewModel(
            accounts,
            SkinLibrary(FakeLauncherPaths(tmp.root), Dispatchers.Unconfined),
            ApplicationProvider.getApplicationContext<Context>(),
        )
        val events = mutableListOf<AccountsEvent>()
        backgroundScope.launch(main) { vm.state.collect {} }
        backgroundScope.launch(main) { vm.events.collect { events += it } }
        return vm to events
    }

    @Test
    fun refreshCatchesIoAndStorageErrorsAndClearsBusy() = runTest(main) {
        val accounts = FailingAccounts().apply {
            onRefresh = { throw IOException("disk full") }
        }
        val (vm, events) = open(accounts)
        vm.refresh(ACCOUNT.id)
        assertFalse(ACCOUNT.id in vm.state.value.refreshing)
        assertEquals(1, events.size)
        assertTrue((events[0] as AccountsEvent.Failed).error is AuthError.Other)

        accounts.onRefresh = { throw GeneralSecurityException("keystore locked") }
        vm.refresh(ACCOUNT.id)
        assertFalse(ACCOUNT.id in vm.state.value.refreshing)
        assertEquals(2, events.size)
        assertTrue((events[1] as AccountsEvent.Failed).error is AuthError.Other)
    }

    @Test
    fun accountActionsCatchIoAndKeystoreExceptions() = runTest(main) {
        val accounts = FailingAccounts().apply {
            onMutate = { throw IOException("storage unavailable") }
        }
        val (vm, events) = open(accounts)
        vm.setDefault(ACCOUNT.id)
        vm.clearDefault()
        vm.move(ACCOUNT.id, -1)
        accounts.onMutate = { throw GeneralSecurityException("keystore failed") }
        vm.remove(ACCOUNT.id)

        assertEquals(4, events.size)
        assertTrue(events.all { it is AccountsEvent.Failed && it.error is AuthError.Other })
    }

    @Test
    fun cancellationIsNotReportedAsFailure() = runTest(main) {
        val accounts = FailingAccounts().apply {
            onRefresh = { throw CancellationException("cancelled") }
            onMutate = { throw CancellationException("cancelled") }
        }
        val (vm, events) = open(accounts)
        vm.refresh(ACCOUNT.id)
        vm.setDefault(ACCOUNT.id)
        assertFalse(ACCOUNT.id in vm.state.value.refreshing)
        assertTrue(events.isEmpty())
    }

    private class FailingAccounts : AccountManager {
        var onRefresh: suspend () -> Account = { ACCOUNT }
        var onMutate: suspend () -> Unit = {}
        override val accounts: Flow<List<Account>> = flowOf(listOf(ACCOUNT))
        override val active: StateFlow<Account?> = MutableStateFlow(ACCOUNT)
        override val offlineUnlocked: Flow<Boolean> = flowOf(true)
        override suspend fun beginSignIn(): SignInRequest = error("unused")
        override suspend fun completeSignIn(redirect: String): Account = error("unused")
        override fun deviceCodeSignIn(): Flow<DeviceCodeState> = error("unused")
        override suspend fun fresh(accountId: String): Account = ACCOUNT
        override suspend fun createOffline(name: String): Account = error("unused")
        override suspend fun setActive(accountId: String) = onMutate()
        override suspend fun clearDefault() = onMutate()
        override suspend fun signOut(accountId: String) = onMutate()
        override suspend fun move(accountId: String, by: Int) = onMutate()
        override suspend fun refresh(accountId: String): Account = onRefresh()
        override suspend fun skins(accountId: String): SkinProfile = error("unused")
        override suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile = error("unused")
        override suspend fun resetSkin(accountId: String): SkinProfile = error("unused")
        override suspend fun setCape(accountId: String, capeId: String?): SkinProfile = error("unused")
    }

    private companion object {
        val ACCOUNT = Account("ms-1", "Steve_99", "069a79f444e94726a5befca90e38aaf5", "2535412345678901", ownsGame = true, accessTokenExpiresAtEpochMs = 0)
    }
}
