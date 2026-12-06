package com.phonelauncher.app.ui.settings.accounts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AccountsUiState(
    val loading: Boolean = true,
    val accounts: List<Account> = emptyList(),
    val defaultId: String? = null,
    val offlineUnlocked: Boolean = false,
    /** Accounts with a refresh in flight. */
    val refreshing: Set<String> = emptySet(),
    val addingOffline: Boolean = false,
    val offlineError: AuthError? = null,
)

sealed interface AccountsEvent {
    data class Refreshed(val name: String) : AccountsEvent
    data class Failed(val error: AuthError) : AccountsEvent
    data object OfflineAdded : AccountsEvent
}

@HiltViewModel
class AccountsViewModel @Inject constructor(
    private val accounts: AccountManager,
    private val skins: SkinLibrary,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    private val refreshing = MutableStateFlow<Set<String>>(emptySet())
    private val offline = MutableStateFlow<Pair<Boolean, AuthError?>>(false to null)
    private val _events = Channel<AccountsEvent>(Channel.BUFFERED)
    val events: Flow<AccountsEvent> = _events.receiveAsFlow()

    val state: StateFlow<AccountsUiState> =
        combine(accounts.accounts, accounts.active, accounts.offlineUnlocked, refreshing, offline) { list, active, unlocked, busy, (adding, error) ->
            AccountsUiState(false, list, active?.id, unlocked, busy, adding, error)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountsUiState())

    fun setDefault(id: String) = run { accounts.setActive(id) }

    /** Prism's Unset default: Play then asks which account to use. */
    fun clearDefault() = run { accounts.clearDefault() }

    fun move(id: String, by: Int) = run { accounts.move(id, by) }

    /** The skin the player wore stays in the shared library, but no longer counts as in use. */
    fun remove(id: String) = run {
        accounts.signOut(id)
        try {
            skins.setOffline(id, null)
        } catch (_: IOException) {
        }
    }

    fun refresh(id: String) {
        if (id in refreshing.value) return
        refreshing.update { it + id }
        viewModelScope.launch {
            try {
                _events.send(AccountsEvent.Refreshed(accounts.refresh(id).username))
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                _events.send(AccountsEvent.Failed(e))
            } catch (_: Exception) {
                _events.send(AccountsEvent.Failed(AuthError.Other(context.getString(R.string.auth_other))))
            } finally {
                refreshing.update { it - id }
            }
        }
    }

    /** Creates an offline player; emits [AccountsEvent.OfflineAdded] on success so the dialog closes even across rotation. */
    fun addOffline(name: String) {
        if (offline.value.first) return
        offline.value = true to null
        viewModelScope.launch {
            var error: AuthError? = null
            var added = false
            try {
                accounts.createOffline(name.trim())
                added = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                error = e
            } catch (e: Exception) {
                error = AuthError.Other(context.getString(R.string.offline_failed))
            } finally {
                offline.value = false to error
            }
            if (added) _events.send(AccountsEvent.OfflineAdded)
        }
    }

    fun clearOfflineError() {
        offline.value = offline.value.first to null
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                _events.send(AccountsEvent.Failed(e))
            } catch (_: Exception) {
                _events.send(AccountsEvent.Failed(AuthError.Other(context.getString(R.string.auth_other))))
            }
        }
    }
}
