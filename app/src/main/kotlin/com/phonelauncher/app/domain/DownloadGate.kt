package com.phonelauncher.app.domain

import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Game files come from Mojang only for a signed-in Microsoft account (one without the game plays the
 * demo), or for an offline player once offline play is unlocked.
 */
@Singleton
class DownloadGate @Inject constructor(private val accounts: AccountManager) {
    val allowed: Flow<Boolean> =
        combine(accounts.accounts, accounts.active, accounts.offlineUnlocked) { list, active, unlocked ->
            // With no default, Play asks for an account, so any account that may download is enough.
            if (active == null) list.any { canDownload(it, unlocked) } else canDownload(active, unlocked)
        }
            .distinctUntilChanged()

    val offlineUnlocked: Flow<Boolean> = accounts.offlineUnlocked

    /** Waits briefly, because the saved accounts load in the background after the process starts. */
    suspend fun check(): Boolean = try {
        withTimeoutOrNull(LOAD_WAIT_MS) { allowed.first { it } } ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    companion object {
        private const val LOAD_WAIT_MS = 3_000L

        fun canDownload(account: Account?, offlineUnlocked: Boolean): Boolean = when {
            account == null -> false
            account.isOffline -> offlineUnlocked
            else -> true
        }
    }
}

/** Thrown when an install is asked for while no account may download game files. */
class SignInNeededException : IllegalStateException("Sign in to download Minecraft")
