package com.phonelauncher.app.ui.logs

import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.SignInRequest
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** One signed-in [account] whose stored token is [token]; the account list carries no token, as the real one never does. */
fun accountsWith(account: Account, token: String) = object : AccountManager {
    override val accounts: Flow<List<Account>> = flowOf(listOf(account))
    override val active: StateFlow<Account?> = MutableStateFlow(account)
    override val offlineUnlocked: Flow<Boolean> = flowOf(true)
    override suspend fun storedAccessToken(accountId: String) = token.takeIf { accountId == account.id }
    override suspend fun beginSignIn(): SignInRequest = error("unused")
    override suspend fun completeSignIn(redirect: String): Account = error("unused")
    override fun deviceCodeSignIn(): Flow<DeviceCodeState> = error("unused")
    override suspend fun fresh(accountId: String): Account = error("fresh would refresh the token")
    override suspend fun createOffline(name: String): Account = error("unused")
    override suspend fun setActive(accountId: String) = Unit
    override suspend fun signOut(accountId: String) = Unit
    override suspend fun move(accountId: String, by: Int) = Unit
    override suspend fun refresh(accountId: String): Account = error("unused")
    override suspend fun skins(accountId: String): SkinProfile = error("unused")
    override suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile = error("unused")
    override suspend fun resetSkin(accountId: String): SkinProfile = error("unused")
    override suspend fun setCape(accountId: String, capeId: String?): SkinProfile = error("unused")
}
