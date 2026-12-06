package com.phonelauncher.auth

import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.isSkinPng
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.SignInRequest
import com.phonelauncher.core.model.SkinProfile
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MicrosoftAccountManager internal constructor(
    private val config: MsaConfig,
    client: OkHttpClient,
    private val store: AuthStore,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
) : AccountManager {

    @Inject
    constructor(config: MsaConfig, client: OkHttpClient, store: AuthStore) :
        this(config, client, store, Clock.systemUTC(), Dispatchers.IO)

    private val api = MicrosoftAuthApi(client, config)
    private val list = MutableStateFlow<AccountList?>(null)
    private val activeAccount = MutableStateFlow<Account?>(null)
    private val loadMutex = Mutex()
    private val writeMutex = Mutex()
    private val refreshMutex = Mutex()
    private val unlocked = MutableStateFlow<Boolean?>(null)
    private val unlockMutex = Mutex()

    override val accounts: Flow<List<Account>> =
        list.onStart { loaded() }.filterNotNull().map { it.accounts }

    override val active: StateFlow<Account?> = activeAccount.asStateFlow()

    override val offlineUnlocked: Flow<Boolean> =
        unlocked.onStart { unlockLoaded() }.filterNotNull().distinctUntilChanged()

    @Volatile
    private var listResetError: AuthError? = null

    init {
        CoroutineScope(SupervisorJob() + io).launch {
            try {
                loaded()
            } catch (e: java.io.IOException) {
                // The next call that needs the list reads it again and reports the failure.
            }
        }
    }

    override suspend fun beginSignIn(): SignInRequest {
        val verifier = Pkce.newVerifier()
        val state = Pkce.newState()
        withContext(io) { store.writePending(PendingSignIn(state, verifier, clock.millis())) }
        if (config.usesPublicClient) return SignInRequest(api.publicAuthorizeUrl(), config.effectiveRedirectUri, state, inApp = true)
        return SignInRequest(api.authorizeUrl(state, Pkce.challenge(verifier)), config.redirectUri, state)
    }

    override suspend fun completeSignIn(redirect: String): Account = withContext(io) {
        val params = redirectParams(redirect)
        val pending = store.readPending()
        if (pending == null || clock.millis() - pending.createdAtEpochMs > PENDING_LIFETIME_MS) {
            throw AuthError.Other("This sign-in timed out. Please start again.")
        }
        // Any app can fire this redirect, so nothing in it counts until the state matches. A wrong state
        // leaves the sign-in pending for the real redirect. The public client's redirect is an https page
        // that only the sign-in WebView reports, and it doesn't return a state.
        if (!config.usesPublicClient && params["state"] != pending.state) {
            throw AuthError.Other("The sign-in answer didn't match this request. Please start again.")
        }
        params["error"]?.let { error ->
            store.clearPending()
            throw if (error == "access_denied") AuthError.Cancelled()
            else AuthError.Other("Microsoft couldn't finish the sign-in. Please try again.")
        }
        val code = params["code"] ?: throw AuthError.Other("Microsoft didn't send a sign-in code. Please try again.")
        store.clearPending()
        signedIn(api.exchangeCode(code, pending.verifier), existing = null, oldRefreshToken = null)
    }

    override fun deviceCodeSignIn(): Flow<DeviceCodeState> = flow {
        requireOwnApp()
        val device = api.requestDeviceCode()
        val expiresAt = clock.millis() + device.expiresIn * 1000
        emit(DeviceCodeState.Code(device.userCode, device.verificationUri, expiresAt))
        var intervalSec = device.interval.coerceAtLeast(1)
        while (true) {
            delay(intervalSec * 1000)
            if (clock.millis() >= expiresAt) throw codeExpired()
            val token = try {
                api.pollDeviceCode(device.deviceCode)
            } catch (e: OAuthException) {
                when (e.code) {
                    "authorization_pending" -> continue
                    "slow_down" -> {
                        intervalSec += SLOW_DOWN_STEP_SEC
                        continue
                    }
                    "expired_token", "code_expired" -> throw codeExpired()
                    "authorization_declined", "access_denied" -> throw AuthError.Cancelled()
                    else -> throw AuthError.Other("Microsoft sign-in failed (${e.code}). Try again.")
                }
            }
            emit(DeviceCodeState.Done(signedIn(token, existing = null, oldRefreshToken = null)))
            return@flow
        }
    }.catch { e ->
        if (e is AuthError) emit(DeviceCodeState.Failed(e)) else throw e
    }.flowOn(io)

    override suspend fun fresh(accountId: String): Account = token(accountId, force = false)

    override suspend fun refresh(accountId: String): Account = token(accountId, force = true)

    private suspend fun token(accountId: String, force: Boolean): Account = withContext(io) {
        refreshMutex.withLock {
            val account = loaded().accounts.firstOrNull { it.id == accountId }
                ?: throw listResetError ?: notSignedIn()
            if (account.isOffline) return@withLock account.copy(accessToken = OFFLINE_ACCESS_TOKEN)
            val secrets = store.readSecrets(accountId)
            if (secrets == null) {
                signOut(accountId)
                throw AuthError.SignInNeeded("Please sign in to ${account.username} again.")
            }
            if (!force && secrets.minecraftTokenExpiresAtEpochMs - clock.millis() > REFRESH_MARGIN_MS) {
                account.copy(
                    accessToken = secrets.minecraftToken,
                    accessTokenExpiresAtEpochMs = secrets.minecraftTokenExpiresAtEpochMs,
                )
            } else {
                // Sign-out doesn't wait for a refresh on the wire, so one that ends after it must not leave secrets behind.
                val renewed = try {
                    renew(account, secrets, force)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (signedOutMeanwhile(accountId)) throw notSignedIn()
                    throw e
                }
                if (signedOutMeanwhile(accountId)) throw notSignedIn()
                renewed
            }
        }
    }

    private suspend fun renew(account: Account, secrets: AccountSecrets, force: Boolean): Account = try {
        // Microsoft may invalidate the old refresh token as soon as it issues a new one, so a cancel must not
        // land between receiving the new one and saving it.
        val msa = withContext(NonCancellable) {
            api.refresh(secrets.refreshToken).also { msa ->
                msa.refreshToken?.let { writeSecretsIfSignedIn(account.id, secrets.copy(refreshToken = it)) }
            }
        }
        signedIn(msa, existing = account, oldRefreshToken = secrets.refreshToken)
    } catch (e: AuthError) {
        if (force) throw e
        when {
            // Signing in again needs the same internet, so the old token lets singleplayer start; servers refuse it.
            e is AuthError.Network -> Unit
            e is AuthError.TooManyRequests || (e is AuthError.Other && e.transient) ->
                if (secrets.minecraftTokenExpiresAtEpochMs <= clock.millis()) throw e
            else -> throw e
        }
        account.copy(
            accessToken = secrets.minecraftToken,
            accessTokenExpiresAtEpochMs = secrets.minecraftTokenExpiresAtEpochMs,
        )
    }

    /** Deletes what a refresh saved for [accountId] when the account was removed while it ran. */
    private suspend fun signedOutMeanwhile(accountId: String): Boolean {
        if (loaded().accounts.any { it.id == accountId }) return false
        withContext(NonCancellable) { store.deleteSecrets(accountId) }
        return true
    }

    /** Sign-out holds [writeMutex] while it drops the account, so a refresh that ends after it can't save secrets again. */
    private suspend fun writeSecretsIfSignedIn(accountId: String, secrets: AccountSecrets) {
        writeMutex.withLock {
            if (loaded().accounts.any { it.id == accountId }) withContext(io) { store.writeSecrets(accountId, secrets) }
        }
    }

    private fun notSignedIn() = AuthError.SignInNeeded("This account isn't signed in.")

    override suspend fun storedAccessToken(accountId: String): String? = withContext(io) {
        store.readSecrets(accountId)?.minecraftToken
    }

    override suspend fun createOffline(name: String): Account {
        if (!OFFLINE_NAME.matches(name)) throw AuthError.InvalidOfflineName()
        if (!unlockLoaded()) throw AuthError.OfflineLocked()
        val uuid = offlineUuid(name)
        var account = Account(
            id = "$OFFLINE_ID_PREFIX$uuid",
            username = name,
            uuid = uuid,
            xuid = null,
            ownsGame = false,
            accessTokenExpiresAtEpochMs = Long.MAX_VALUE,
            type = AccountType.OFFLINE,
        )
        update { current ->
            val existing = current.accounts.firstOrNull { it.id == account.id }
            if (existing != null) {
                account = existing
                current
            } else {
                AccountList(current.activeId, current.accounts + account)
            }
        }
        return account.copy(accessToken = OFFLINE_ACCESS_TOKEN)
    }

    override suspend fun setActive(accountId: String) {
        update { current ->
            if (current.accounts.none { it.id == accountId }) throw AuthError.Other("This account isn't signed in.")
            current.copy(activeId = accountId)
        }
    }

    override suspend fun clearDefault() {
        update { current -> current.copy(activeId = null) }
    }

    override suspend fun signOut(accountId: String) = withContext(NonCancellable) {
        update { current ->
            val remaining = current.accounts.filterNot { it.id == accountId }
            val activeId = if (current.activeId == accountId) remaining.firstOrNull { !it.isOffline }?.id else current.activeId
            withContext(io) { store.deleteSecrets(accountId) }
            AccountList(activeId, remaining)
        }
    }

    override suspend fun move(accountId: String, by: Int) {
        update { current ->
            val from = current.accounts.indexOfFirst { it.id == accountId }
            if (from < 0) throw AuthError.Other("This account isn't signed in.")
            val to = (from + by).coerceIn(0, current.accounts.lastIndex)
            current.copy(accounts = current.accounts.toMutableList().apply { add(to, removeAt(from)) })
        }
    }

    override suspend fun skins(accountId: String): SkinProfile {
        val profile = withSkinToken(accountId) { api.profile(it) } ?: throw AuthError.Other("This account has no Minecraft profile yet.")
        return remember(accountId, profile)
    }

    override suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile {
        if (!isSkinPng(png)) throw AuthError.Other("Pick a 64×64 or 64×32 PNG skin.")
        return remember(accountId, withSkinToken(accountId) { api.uploadSkin(it, png, variant) })
    }

    override suspend fun resetSkin(accountId: String): SkinProfile {
        return remember(accountId, withSkinToken(accountId) { api.resetSkin(it) })
    }

    override suspend fun setCape(accountId: String, capeId: String?): SkinProfile {
        val profile = withSkinToken(accountId) { if (capeId == null) api.hideCape(it) else api.showCape(it, capeId) }
        return remember(accountId, profile)
    }

    /** Runs [call] with the account's token; when Minecraft refuses it, signs in again once and retries. */
    private suspend fun <T> withSkinToken(accountId: String, call: suspend (token: String) -> T): T {
        val account = fresh(accountId)
        if (account.isOffline) throw AuthError.Other("Offline players have no skin on Minecraft's servers.")
        try {
            return withContext(io) { call(account.accessToken) }
        } catch (_: TokenRejected) {
        }
        val renewed = refresh(accountId)
        try {
            return withContext(io) { call(renewed.accessToken) }
        } catch (_: TokenRejected) {
            throw AuthError.Other("Your sign-in has expired. Refresh the account and try again.")
        }
    }

    private suspend fun remember(accountId: String, profile: MinecraftProfile): SkinProfile {
        val url = profile.activeSkinUrl
        if (loaded().accounts.any { it.id == accountId && it.skinUrl != url }) {
            update { current -> current.copy(accounts = current.accounts.map { if (it.id == accountId) it.copy(skinUrl = url) else it }) }
        }
        return profile.toSkinProfile()
    }

    private suspend fun signedIn(msa: MsaToken, existing: Account?, oldRefreshToken: String?): Account {
        val refreshToken = msa.refreshToken ?: oldRefreshToken
            ?: throw AuthError.Other("Microsoft didn't allow staying signed in. Please try again.")
        val xbl = api.xboxUserToken(msa.accessToken)
        val xsts = api.xstsToken(xbl.token, Endpoints.RP_MINECRAFT)
        val userHash = xsts.userHash ?: xbl.userHash
            ?: throw AuthError.Other("Xbox Live sent an incomplete answer. Try again.")
        val xboxIdentity = try {
            api.xstsToken(xbl.token, Endpoints.RP_XBOX).displayClaims.xui.firstOrNull()
        } catch (e: AuthError) {
            null
        }
        val minecraft = api.minecraftLogin(userHash, xsts.token)
        val expiresAt = clock.millis() + minecraft.expiresIn * 1000
        val entitled = api.entitlements(minecraft.accessToken).items.any { it.name in OWNERSHIP_ITEMS }
        val profile = api.profile(minecraft.accessToken)
        val xuid = xboxIdentity?.xid ?: existing?.xuid

        val account = Account(
            id = existing?.id ?: xuid ?: minecraft.username,
            username = profile?.name ?: xboxIdentity?.gtg ?: existing?.username ?: FALLBACK_NAME,
            uuid = (profile?.id ?: minecraft.username).replace("-", ""),
            xuid = xuid,
            ownsGame = entitled && profile != null,
            accessTokenExpiresAtEpochMs = expiresAt,
            skinUrl = profile?.activeSkinUrl,
        )
        var removed = false
        withContext(NonCancellable) {
            update { current ->
                if (existing != null && current.accounts.none { it.id == existing.id }) {
                    removed = true
                    return@update current
                }
                val replaced = current.accounts.filter { it.id == account.id || (!it.isOffline && it.uuid == account.uuid) }
                withContext(io) {
                    replaced.filter { it.id != account.id }.forEach { store.deleteSecrets(it.id) }
                    store.writeSecrets(account.id, AccountSecrets(refreshToken, minecraft.accessToken, expiresAt))
                }
                val index = current.accounts.indexOfFirst { it in replaced }
                val others = current.accounts - replaced.toSet()
                val accounts = if (index >= 0) {
                    others.toMutableList().apply { add(index.coerceAtMost(size), account) }
                } else {
                    others + account
                }
                // Only the very first account becomes the default, so a cleared default stays cleared.
                val active = when {
                    current.accounts.isEmpty() -> account.id
                    replaced.any { it.id == current.activeId } -> account.id
                    else -> current.activeId
                }
                AccountList(active, accounts)
            }
        }
        if (removed) throw notSignedIn()
        listResetError = null
        if (account.ownsGame) markUnlocked()
        return account.copy(accessToken = minecraft.accessToken)
    }

    /**
     * Accounts saved before the flag existed were verified when they signed in, so an owned Microsoft
     * account already in the list counts as the unlock.
     */
    private suspend fun unlockLoaded(): Boolean {
        unlocked.value?.let { return it }
        return unlockMutex.withLock {
            unlocked.value ?: run {
                val flagged = withContext(io) { store.readFlags().offlineUnlocked }
                val value = flagged || loaded().accounts.any { it.type == AccountType.MICROSOFT && it.ownsGame }
                if (value && !flagged) withContext(io) { store.writeFlags(AuthFlags(offlineUnlocked = true)) }
                value
            }.also { unlocked.value = it }
        }
    }

    private suspend fun markUnlocked() {
        if (unlockLoaded()) return
        unlockMutex.withLock {
            withContext(io) { store.writeFlags(AuthFlags(offlineUnlocked = true)) }
            unlocked.value = true
        }
    }

    private suspend fun loaded(): AccountList {
        list.value?.let { return it }
        return loadMutex.withLock {
            list.value ?: withContext(io) {
                try {
                    store.readList()
                } catch (e: AccountListCorruptException) {
                    listResetError = AuthError.Other("Your saved accounts were damaged and had to be reset. Please sign in again.")
                    AccountList()
                }
            }.also(::publish)
        }
    }

    private suspend fun update(transform: suspend (AccountList) -> AccountList) {
        writeMutex.withLock {
            val next = transform(loaded())
            withContext(io) { store.writeList(next) }
            publish(next)
        }
    }

    private fun publish(next: AccountList) {
        list.value = next
        activeAccount.value = next.accounts.firstOrNull { it.id == next.activeId }
    }

    /** The device code needs an Azure app of our own; the public client can't use it. */
    private fun requireOwnApp() {
        if (config.usesPublicClient) throw AuthError.NotConfigured()
    }

    private fun codeExpired() = AuthError.Other("The sign-in code expired. Please start again.")

    private fun redirectParams(redirect: String): Map<String, String> {
        val uri = try {
            URI(redirect)
        } catch (e: java.net.URISyntaxException) {
            throw AuthError.Other("The sign-in answer couldn't be read. Please try again.")
        }
        val expected = URI(config.effectiveRedirectUri)
        if (!uri.scheme.equals(expected.scheme, ignoreCase = true) || uri.host != expected.host ||
            (!expected.path.isNullOrEmpty() && uri.path != expected.path)
        ) {
            throw AuthError.Other("The sign-in answer came to the wrong address. Please try again.")
        }
        return uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate { part ->
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }

    private companion object {

        const val REFRESH_MARGIN_MS = 5 * 60 * 1000L
        const val PENDING_LIFETIME_MS = 30 * 60 * 1000L
        const val SLOW_DOWN_STEP_SEC = 5L
        const val FALLBACK_NAME = "Player"
        const val OFFLINE_ID_PREFIX = "offline:"
        const val OFFLINE_ACCESS_TOKEN = "0"
        val OFFLINE_NAME = Regex("^[A-Za-z0-9_]{3,16}$")
        val OWNERSHIP_ITEMS = setOf(
            "product_minecraft",
            "game_minecraft",
            "product_game_pass_pc",
            "product_game_pass_ultimate",
        )
    }
}

/** Name-based UUID v3 of "OfflinePlayer:<name>", the UUID the game itself gives offline players. */
internal fun offlineUuid(name: String): String =
    UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(Charsets.UTF_8)).toString().replace("-", "")
