package com.phonelauncher.app.ui.firstrun

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceCodeState
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfiler
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.phonelauncher.app.auth.BrowserSignIn
import javax.inject.Inject

sealed interface SignInStep {
    data object Idle : SignInStep
    data object Starting : SignInStep
    /** Waiting for Microsoft to send the browser back; [opened] stops the tab reopening on recomposition. */
    data class InBrowser(val url: String, val opened: Boolean = false) : SignInStep
    /** Microsoft's page is open in the app's own WebView; [redirectUri] is the page that ends it. */
    data class InApp(val url: String, val redirectUri: String) : SignInStep
    data object Completing : SignInStep
    data class ShowCode(val code: String, val url: String) : SignInStep
    data class Failed(val error: AuthError) : SignInStep
}

data class PhoneSummary(val device: DeviceProfile, val heapMb: Int, val graphicsMode: RendererId, val tooLowForMods: Boolean)

data class FirstRunUiState(
    val account: Account? = null,
    val signIn: SignInStep = SignInStep.Idle,
    val offlineUnlocked: Boolean = false,
    val offlineName: String = "",
    val offlineError: Boolean = false,
    /** Creating the offline player failed for a reason other than the name. */
    val offlineFailed: Boolean = false,
    val scanning: Boolean = false,
    val scanFailed: Boolean = false,
    val phone: PhoneSummary? = null,
    /** 0 is sign-in, 1 is "Your phone"; null until the saved step is read. */
    val step: Int? = null,
) {
    val offlineNameValid: Boolean get() = OFFLINE_NAME.matches(offlineName)
    val offlineNameTooLong: Boolean get() = offlineName.length > MAX_OFFLINE_NAME

    companion object {
        const val MAX_OFFLINE_NAME = 16
        val OFFLINE_NAME = Regex("^[A-Za-z0-9_]{3,16}$")
    }
}

/** Sign-in (browser, or device code as a fallback; offline players once unlocked) shared by First run and the Sign in screen. */
@HiltViewModel
class FirstRunViewModel @Inject constructor(
    private val accounts: AccountManager,
    private val profiler: DeviceProfiler,
    private val autoSetup: AutoSetup,
    private val heap: HeapPolicy,
    private val settings: SettingsRepository,
    private val browser: BrowserSignIn,
    private val progress: FirstRunProgress,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    private val _state = MutableStateFlow(FirstRunUiState())
    val state: StateFlow<FirstRunUiState> = _state.asStateFlow()
    private val _signedIn = Channel<Unit>(Channel.BUFFERED)
    /** Emits when a Microsoft sign-in completes or an offline account is created. */
    val signedIn: Flow<Unit> = _signedIn.receiveAsFlow()
    private val _finished = Channel<Unit>(Channel.BUFFERED)
    /** Emits once first run is saved as done, so the screen showing it then can move on. */
    val finished: Flow<Unit> = _finished.receiveAsFlow()
    private var signInJob: Job? = null
    /** The browser sign-in this screen started or picked up; results of any other attempt belong to another screen. */
    private var attempt: Long? = null
    private var offlineJob: Job? = null

    init {
        viewModelScope.launch {
            val saved = progress.load()
            _state.update { it.copy(step = it.step ?: saved) }
        }
        viewModelScope.launch { accounts.active.collect { a -> _state.update { it.copy(account = a) } } }
        viewModelScope.launch { accounts.offlineUnlocked.collect { u -> _state.update { it.copy(offlineUnlocked = u) } } }
        viewModelScope.launch {
            browser.state.collect { b ->
                val id = when (b) {
                    BrowserSignIn.State.Idle -> return@collect
                    is BrowserSignIn.State.Completing -> b.attempt
                    is BrowserSignIn.State.Failed -> b.attempt
                    is BrowserSignIn.State.Done -> b.attempt
                }
                // A redirect from before the app was killed has no owner yet, so the first screen to see it takes it.
                if (id != attempt && !(attempt == null && id == BrowserSignIn.COLD_START)) return@collect
                attempt = id
                when (b) {
                    is BrowserSignIn.State.Completing -> _state.update { it.copy(signIn = SignInStep.Completing) }
                    is BrowserSignIn.State.Failed -> {
                        _state.update { it.copy(signIn = SignInStep.Failed(b.error)) }
                        browser.consume(id)
                    }
                    is BrowserSignIn.State.Done -> {
                        _state.update { it.copy(signIn = SignInStep.Idle) }
                        browser.consume(id)
                        _signedIn.trySend(Unit)
                    }
                    BrowserSignIn.State.Idle -> Unit
                }
            }
        }
    }

    /** Opens Microsoft's sign-in page in a Custom Tab; the redirect comes back through [BrowserSignIn]. */
    fun signIn() {
        signInJob?.cancel()
        attempt = browser.expect()
        signInJob = viewModelScope.launch {
            _state.update { it.copy(signIn = SignInStep.Starting) }
            try {
                val request = accounts.beginSignIn()
                _state.update {
                    it.copy(signIn = if (request.inApp) SignInStep.InApp(request.authorizeUrl, request.redirectUri) else SignInStep.InBrowser(request.authorizeUrl))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                _state.update { it.copy(signIn = SignInStep.Failed(e)) }
            } catch (e: Exception) {
                _state.update { it.copy(signIn = SignInStep.Failed(AuthError.Network(e))) }
            }
        }
    }

    /** The WebView reached the redirect page; the code in it is exchanged through [BrowserSignIn]. */
    fun webSignInRedirect(redirect: String) {
        if (_state.value.signIn !is SignInStep.InApp) return
        browser.complete(redirect)
    }

    fun webSignInFailed() = _state.update { s ->
        if (s.signIn is SignInStep.InApp) s.copy(signIn = SignInStep.Failed(AuthError.Network(java.io.IOException("The sign-in page didn't load")))) else s
    }

    fun browserOpened() = _state.update { s ->
        val step = s.signIn
        if (step is SignInStep.InBrowser) s.copy(signIn = step.copy(opened = true)) else s
    }

    /** The device-code flow, for phones where the browser can't come back to the app. */
    fun signInWithCode() {
        signInJob?.cancel()
        dropBrowserAttempt()
        signInJob = viewModelScope.launch {
            _state.update { it.copy(signIn = SignInStep.Starting) }
            try {
                accounts.deviceCodeSignIn().collect { s ->
                    when (s) {
                        is DeviceCodeState.Code -> _state.update { it.copy(signIn = SignInStep.ShowCode(s.userCode, s.verificationUri)) }
                        is DeviceCodeState.Done -> {
                            _state.update { it.copy(signIn = SignInStep.Idle, account = s.account) }
                            _signedIn.trySend(Unit)
                        }
                        is DeviceCodeState.Failed -> _state.update { it.copy(signIn = SignInStep.Failed(s.error)) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError) {
                _state.update { it.copy(signIn = SignInStep.Failed(e)) }
            } catch (e: Exception) {
                _state.update { it.copy(signIn = SignInStep.Failed(AuthError.Network(e))) }
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        dropBrowserAttempt()
        _state.update { it.copy(signIn = SignInStep.Idle) }
    }

    private fun dropBrowserAttempt() {
        attempt?.let(browser::cancel)
        attempt = null
    }

    /** Leaving the screen gives up its browser sign-in, so the result can't close a sign-in screen opened later. */
    override fun onCleared() {
        dropBrowserAttempt()
    }

    fun setOfflineName(name: String) = _state.update { it.copy(offlineName = name, offlineError = false, offlineFailed = false) }

    fun next() = goTo(1)

    /** Back from "Your phone" returns to sign-in; false on the first step, so Back leaves the app. */
    fun back(): Boolean {
        if ((_state.value.step ?: 0) == 0) return false
        goTo(0)
        return true
    }

    private fun goTo(step: Int) {
        _state.update { it.copy(step = step) }
        viewModelScope.launch { progress.save(step) }
    }

    fun playOffline() {
        if (offlineJob?.isActive == true) return
        val name = _state.value.offlineName
        if (!_state.value.offlineNameValid) {
            _state.update { it.copy(offlineError = true) }
            return
        }
        offlineJob = viewModelScope.launch {
            try {
                val created = accounts.createOffline(name)
                // Picked by name on the first-run page, so it is the user's choice rather than an automatic default.
                if (accounts.active.value == null) accounts.setActive(created.id)
                _state.update { it.copy(offlineName = "") }
                _signedIn.trySend(Unit)
            } catch (e: AuthError) {
                _state.update { it.copy(offlineError = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(offlineFailed = true) }
            }
        }
    }

    fun scan() {
        if (_state.value.scanning) return
        viewModelScope.launch {
            _state.update { it.copy(scanning = true, scanFailed = false) }
            try {
                val device = profiler.profile()
                val sample = Instance(id = "first-run", name = "", minecraftVersion = "1.21.4", loader = Loader.FABRIC, createdAtEpochMs = 0)
                val config = withContext(io) { autoSetup.recommend(device, sample) }
                val heapMb = heap.defaultHeapMb(device)
                _state.update { it.copy(scanning = false, phone = PhoneSummary(device, heapMb, config.renderer, heap.isTooLowForMods(heapMb))) }
            } catch (e: CancellationException) {
                _state.update { it.copy(scanning = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(scanning = false, scanFailed = true) }
            }
        }
    }

    private var finishing: Job? = null

    fun finish() {
        if (finishing != null) return
        finishing = viewModelScope.launch {
            try {
                settings.update { it.copy(firstRunDone = true) }
                progress.clear()
                _finished.send(Unit)
            } catch (e: CancellationException) {
                finishing = null
                throw e
            } catch (e: Exception) {
                finishing = null
            }
        }
    }
}
