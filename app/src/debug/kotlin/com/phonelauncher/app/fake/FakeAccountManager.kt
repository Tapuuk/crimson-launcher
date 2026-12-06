package com.phonelauncher.app.fake

import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.Cape
import com.phonelauncher.core.model.SignInRequest
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeAccountManager @Inject constructor(private val timing: FakeTiming) : AccountManager {
    private val list = MutableStateFlow<List<Account>>(emptyList())
    private val activeState = MutableStateFlow<Account?>(null)

    override val accounts: Flow<List<Account>> = list
    override val active: StateFlow<Account?> = activeState

    /** Thrown by [fresh], to stand in for a refresh that Microsoft turns down. */
    var freshError: AuthError? = null

    private val unlocked = MutableStateFlow(false)
    override val offlineUnlocked: Flow<Boolean> = unlocked

    override suspend fun createOffline(name: String): Account {
        if (!unlocked.value) throw AuthError.OfflineLocked()
        if (!OFFLINE_NAME.matches(name)) throw AuthError.InvalidOfflineName()
        return add(
            Account(
                id = "offline-$name",
                username = name,
                uuid = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()).toString().replace("-", ""),
                xuid = null,
                ownsGame = true,
                accessTokenExpiresAtEpochMs = Long.MAX_VALUE,
                type = AccountType.OFFLINE,
            ),
        )
    }

    override suspend fun beginSignIn(): SignInRequest =
        SignInRequest("https://login.live.com/oauth20_authorize.srf?fake=1", "com.crimsonlauncher://auth", "fake-state")

    override suspend fun completeSignIn(redirect: String): Account = add(sample())

    override fun deviceCodeSignIn(): Flow<DeviceCodeState> = flow {
        emit(DeviceCodeState.Code("FAKE-7Q2K", "https://www.microsoft.com/link", System.currentTimeMillis() + 900_000))
        timing.pause(4_000)
        emit(DeviceCodeState.Done(add(sample())))
    }

    override suspend fun fresh(accountId: String): Account {
        timing.pause(300)
        freshError?.let { throw it }
        return list.value.first { it.id == accountId }.copy(accessToken = "fake-token")
    }

    override suspend fun setActive(accountId: String) {
        activeState.value = list.value.firstOrNull { it.id == accountId }
    }

    override suspend fun clearDefault() {
        activeState.value = null
    }

    override suspend fun signOut(accountId: String) {
        list.update { l -> l.filterNot { it.id == accountId } }
        if (activeState.value?.id == accountId) activeState.value = list.value.firstOrNull { !it.isOffline }
    }

    override suspend fun move(accountId: String, by: Int) {
        list.update { l ->
            val from = l.indexOfFirst { it.id == accountId }
            if (from < 0) return@update l
            l.toMutableList().apply { add((from + by).coerceIn(0, l.lastIndex), removeAt(from)) }
        }
    }

    override suspend fun refresh(accountId: String): Account {
        timing.pause(800)
        return fresh(accountId)
    }

    private val skinProfiles = mutableMapOf<String, SkinProfile>()

    override suspend fun skins(accountId: String): SkinProfile {
        timing.pause(400)
        val account = list.value.first { it.id == accountId }
        if (account.isOffline) throw AuthError.Other("Offline players have no skin on Minecraft's servers.")
        return skinProfiles.getOrPut(accountId) {
            SkinProfile(
                skinUrl = null,
                variant = SkinVariant.CLASSIC,
                capes = listOf(Cape("cape-migrator", "Migrator", ""), Cape("cape-vanilla", "Vanilla", "")),
                activeCapeId = "cape-migrator",
            )
        }
    }

    override suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile {
        val current = skins(accountId)
        timing.pause(1_200)
        return current.copy(variant = variant).also { skinProfiles[accountId] = it }
    }

    override suspend fun resetSkin(accountId: String): SkinProfile {
        val current = skins(accountId)
        timing.pause(800)
        list.update { l -> l.map { if (it.id == accountId) it.copy(skinUrl = null) else it } }
        return current.copy(skinUrl = null, variant = SkinVariant.CLASSIC).also { skinProfiles[accountId] = it }
    }

    override suspend fun setCape(accountId: String, capeId: String?): SkinProfile {
        val current = skins(accountId)
        timing.pause(600)
        return current.copy(activeCapeId = capeId).also { skinProfiles[accountId] = it }
    }

    /** Demo starts only: a real skin and capes on textures.minecraft.net, so the Skins page has something to draw. */
    fun demoSkin(accountId: String, skinUrl: String, variant: SkinVariant) {
        val texture = "http://textures.minecraft.net/texture/"
        skinProfiles[accountId] = SkinProfile(
            skinUrl = skinUrl,
            variant = variant,
            capes = listOf(
                Cape("cape-migrator", "Migrator", texture + "2340c0e03dd24a11b15a8b33c2a7e9e32abb2051b2481d0ba7defd635ca7a933"),
                Cape("cape-vanilla", "Vanilla", texture + "f9a76537647989f9a0b6d001e320dac591c359e9e61a31f4ce11c88f207f0ad4"),
            ),
            activeCapeId = "cape-migrator",
        )
        list.update { l -> l.map { if (it.id == accountId) it.copy(skinUrl = skinUrl) else it } }
    }

    /** Demo starts only: signed out with offline locked or unlocked, or signed in. */
    fun seed(signedIn: Boolean, offlineUnlocked: Boolean) {
        list.value = emptyList()
        activeState.value = null
        unlocked.value = offlineUnlocked
        if (signedIn) add(sample())
    }

    /** Locks offline play again, as when the account that owns the game signs out. */
    fun lockOffline() {
        unlocked.value = false
    }

    fun add(account: Account): Account {
        if (account.type == AccountType.MICROSOFT && account.ownsGame) unlocked.value = true
        val first = list.value.isEmpty()
        list.update { l -> l.filterNot { it.id == account.id } + account }
        if (first && !account.isOffline) activeState.value = account
        return account
    }

    companion object {
        val OFFLINE_NAME = Regex("^[A-Za-z0-9_]{3,16}$")
    }

    private fun sample(): Account {
        val n = list.value.size
        return Account(
            id = "acc-$n",
            username = if (n == 0) "Steve_Builds" else "Alex_$n",
            uuid = FakeData.sha1Of("uuid$n").take(32),
            xuid = "2535${n}0000000",
            ownsGame = n == 0,
            accessTokenExpiresAtEpochMs = System.currentTimeMillis() + 86_400_000,
        )
    }
}
