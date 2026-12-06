package com.phonelauncher.app.auth

import com.phonelauncher.app.di.AppScope
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finishes a Custom Tab sign-in when Microsoft redirects to the app's auth scheme. Runs in the
 * app scope, since the redirect may arrive in a new process with no sign-in screen open.
 */
@Singleton
class BrowserSignIn @Inject constructor(
    private val accounts: AccountManager,
    @param:AppScope private val scope: CoroutineScope,
) {
    sealed interface State {
        data object Idle : State
        data object Completing : State
        data class Failed(val error: AuthError) : State
        data object Done : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val lock = Mutex()
    @Volatile private var signedIn = false

    /** Called when a new browser sign-in starts, so its redirect is handled again. */
    fun expect() {
        signedIn = false
    }

    /**
     * Redirects are handled one at a time. Once one signs in, later ones are ignored until [expect],
     * so a replayed or forged redirect can't turn a finished sign-in into an error.
     */
    fun complete(redirect: String) {
        scope.launch {
            lock.withLock {
                if (signedIn) return@withLock
                _state.value = State.Completing
                _state.value = try {
                    accounts.completeSignIn(redirect)
                    signedIn = true
                    State.Done
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthError) {
                    State.Failed(e)
                } catch (e: Exception) {
                    State.Failed(AuthError.Network(e))
                }
            }
        }
    }

    fun reset() {
        if (_state.value !is State.Completing) _state.value = State.Idle
    }
}
