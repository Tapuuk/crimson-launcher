package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class AccountType { MICROSOFT, OFFLINE }

@Serializable
data class Account(
    val id: String,
    val username: String,
    /** Minecraft profile UUID without dashes. */
    val uuid: String,
    val xuid: String?,
    val ownsGame: Boolean,
    /** Never persisted in plain text; the auth module keeps it encrypted with the Android Keystore. */
    @kotlinx.serialization.Transient val accessToken: String = "",
    val accessTokenExpiresAtEpochMs: Long,
    val skinUrl: String? = null,
    val type: AccountType = AccountType.MICROSOFT,
) {
    val isDemo: Boolean get() = type == AccountType.MICROSOFT && !ownsGame
    val isOffline: Boolean get() = type == AccountType.OFFLINE

    override fun toString(): String =
        "Account(id=$id, username=$username, uuid=$uuid, ownsGame=$ownsGame, accessToken=<redacted>)"
}

enum class SkinVariant { CLASSIC, SLIM }

/** Far more than any real skin, which is a few kilobytes; a bigger file is not a skin. */
const val MAX_SKIN_BYTES = 256 * 1024

data class Cape(val id: String, val name: String, val url: String)

/** The skin and capes Minecraft's servers have for an account; URLs point at textures.minecraft.net. */
data class SkinProfile(
    val skinUrl: String?,
    val variant: SkinVariant,
    val capes: List<Cape>,
    val activeCapeId: String?,
)

/** [inApp] is set when the page must load in the app's own WebView, because the redirect is an https page no app can receive. */
data class SignInRequest(val authorizeUrl: String, val redirectUri: String, val state: String, val inApp: Boolean = false)

sealed interface DeviceCodeState {
    data class Code(val userCode: String, val verificationUri: String, val expiresAtEpochMs: Long) : DeviceCodeState
    data class Done(val account: Account) : DeviceCodeState
    data class Failed(val error: AuthError) : DeviceCodeState
}

sealed class AuthError(message: String) : Exception(message) {
    class NotConfigured : AuthError("No Microsoft client ID is set. Add msa.clientId to local.properties.")
    class AppNotApproved : AuthError("This app's Azure client ID needs Mojang's approval for Minecraft sign-in (HTTP 403). Apply at aka.ms/mce-reviewappid.")
    class NoXboxAccount : AuthError("This Microsoft account has no Xbox profile")
    class ChildAccount : AuthError("This account needs to be added to a family by an adult")
    class RegionUnavailable : AuthError("Xbox Live isn't available in this account's country")
    class Cancelled : AuthError("Sign-in was cancelled")
    class Network(cause: Throwable) : AuthError(cause.message ?: "Network error")
    class OfflineLocked : AuthError("Sign in once with a Microsoft account that owns Minecraft to unlock offline players.")
    class InvalidOfflineName : AuthError("Use 3 to 16 letters, numbers or _ for the name.")
    class TooManyRequests : AuthError("Too many requests. Try again in a minute.")
    /** Only signing in to the account again helps, unlike the other errors, which can pass on their own. */
    class SignInNeeded(message: String = "Your Microsoft sign-in has expired. Please sign in again.") : AuthError(message)
    /** [transient] marks a server hiccup (HTTP 429 or 5xx, or an unreadable answer) that can pass on its own. */
    class Other(message: String, val transient: Boolean = false) : AuthError(message)
}

interface AccountManager {
    val accounts: Flow<List<Account>>
    val active: StateFlow<Account?>

    /** Auth code: the UI opens [SignInRequest.authorizeUrl] in a Custom Tab, or in a WebView when [SignInRequest.inApp]. */
    suspend fun beginSignIn(): SignInRequest
    suspend fun completeSignIn(redirect: String): Account

    fun deviceCodeSignIn(): Flow<DeviceCodeState>

    /**
     * Returns the account with a valid access token, refreshing it when needed. Without internet it returns the
     * last token even when expired, so singleplayer still starts.
     */
    suspend fun fresh(accountId: String): Account

    /** The Minecraft access token saved for the account, without refreshing it; null for offline or unknown accounts. */
    suspend fun storedAccessToken(accountId: String): String? = null
    /** True once a Microsoft account that owns the game was verified on this phone; stays true after sign-out. */
    val offlineUnlocked: Flow<Boolean>

    /** Creates an offline player (UUID v3 of "OfflinePlayer:<name>"); throws OfflineLocked or InvalidOfflineName. */
    suspend fun createOffline(name: String): Account

    suspend fun setActive(accountId: String)

    /** Leaves no default account, so Play asks which account to use; [active] becomes null. */
    suspend fun clearDefault(): Unit = throw UnsupportedOperationException()
    suspend fun signOut(accountId: String)

    /** Moves the account [by] places in the list; negative moves it up. */
    suspend fun move(accountId: String, by: Int)

    /** Gets a new token and reloads the profile now, however long the old token had left. */
    suspend fun refresh(accountId: String): Account

    suspend fun skins(accountId: String): SkinProfile
    /** [png] must be a 64×64 or 64×32 PNG of at most [MAX_SKIN_BYTES], else AuthError.Other. */
    suspend fun uploadSkin(accountId: String, png: ByteArray, variant: SkinVariant): SkinProfile
    /** Goes back to the default skin Minecraft picks for the account. */
    suspend fun resetSkin(accountId: String): SkinProfile
    /** A null [capeId] hides the cape. */
    suspend fun setCape(accountId: String, capeId: String?): SkinProfile
}
