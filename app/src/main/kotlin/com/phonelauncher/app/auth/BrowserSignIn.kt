package com.phonelauncher.app.auth

import com.phonelauncher.app.di.AppScope
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
        data class Completing(val attempt: Long) : State
        data class Failed(val error: AuthError, val attempt: Long) : State
        data class Done(val attempt: Long) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val lock = Mutex()
    private var attempt = COLD_START
    /** False once the current attempt signed in or was cancelled, so its late or replayed redirects are ignored. */
    private var accepting = true
    private var work = SupervisorJob(scope.coroutineContext[Job])

    /** Starts a new browser sign-in and returns its attempt; any earlier attempt is dropped. */
    @Synchronized
    fun expect(): Long {
        work.cancel()
        work = SupervisorJob(scope.coroutineContext[Job])
        attempt++
        accepting = true
        _state.value = State.Idle
        return attempt
    }

    /** Drops [owner]'s attempt if it is still the current one: its pending exchange stops and later redirects are ignored. */
    @Synchronized
    fun cancel(owner: Long) {
        if (owner != attempt) return
        work.cancel()
        work = SupervisorJob(scope.coroutineContext[Job])
        accepting = false
        _state.value = State.Idle
    }

    /**
     * Redirects are handled one at a time. Once one signs in, later ones are ignored until [expect],
     * so a replayed or forged redirect can't turn a finished sign-in into an error.
     */
    @Synchronized
    fun complete(redirect: String) {
        if (!accepting) return
        val id = attempt
        scope.launch(work) {
            lock.withLock {
                if (!publish(id, State.Completing(id))) return@withLock
                val result = try {
                    accounts.completeSignIn(redirect)
                    State.Done(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthError) {
                    State.Failed(e, id)
                } catch (e: Exception) {
                    State.Failed(AuthError.Network(e), id)
                }
                publish(id, result)
            }
        }
    }

    @Synchronized
    private fun publish(id: Long, next: State): Boolean {
        if (id != attempt || !accepting) return false
        if (next is State.Done) accepting = false
        _state.value = next
        return true
    }

    /** Clears [owner]'s finished result once it has been handled, so no later screen sees it again. */
    @Synchronized
    fun consume(owner: Long) {
        val s = _state.value
        if ((s is State.Done && s.attempt == owner) || (s is State.Failed && s.attempt == owner)) _state.value = State.Idle
    }

    companion object {
        /** The attempt a redirect belongs to when no sign-in started in this process, as after the app was killed in the browser. */
        const val COLD_START = 0L
    }
}
