package com.phonelauncher.app.ui.nav

import java.util.Optional
import kotlin.jvm.optionals.getOrNull
import android.app.Activity
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.core.model.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.incoming.ExternalIntentActivity
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import java.io.File
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    settingsRepo: SettingsRepository,
    private val startup: Startup,
    private val paths: LauncherPaths,
    private val browserSignIn: BrowserSignIn,
    private val launcher: LaunchController,
    private val demo: Optional<DemoStarter>,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val launch: StateFlow<LaunchState> = launcher.state
    val closeAsk = launcher.closeAsk

    private val _demoStack = MutableStateFlow<List<Any>?>(null)
    val demoStack: StateFlow<List<Any>?> = _demoStack.asStateFlow()
    var demoFontScale = 1f
        private set
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()
    private var started = false

    fun start(intent: Intent?, debuggable: Boolean) {
        if (started) return
        started = true
        viewModelScope.launch {
            if (debuggable && intent != null) {
                demo.getOrNull()?.let { starter ->
                    demoFontScale = starter.fontScale(intent)
                    _demoStack.value = starter.stack(intent)
                }
            }
            startup.awaitFolders()
            settings.first { it != null }
            _ready.value = true
        }
    }

    private val _navRequests = Channel<Any>(Channel.BUFFERED)

    /** Routes to open because another app handed something back. */
    val navRequests: Flow<Any> = _navRequests.receiveAsFlow()

    /** Handles Microsoft's sign-in redirect and files the browser opened, forwarded by ExternalIntentActivity. */
    fun handleExternal(intent: Intent?) {
        when (intent?.action) {
            ExternalIntentActivity.ACTION_AUTH_REDIRECT -> intent.getStringExtra(ExternalIntentActivity.EXTRA_REDIRECT)?.let(browserSignIn::complete)
            ExternalIntentActivity.ACTION_INCOMING_MODPACK -> {
                val path = intent.getStringExtra(ExternalIntentActivity.EXTRA_FILE)
                viewModelScope.launch {
                    path?.let(::File)?.takeIf { isIncoming(it) }?.let { _navRequests.send(ModpackImportRoute(it.path)) }
                }
            }
        }
    }

    /** Only files ExternalIntentActivity copied in are accepted; anything else could be one of our own. */
    private suspend fun isIncoming(file: File): Boolean = withContext(io) {
        val root = paths.cacheDir.resolve("incoming").canonicalFile
        file.canonicalFile.path.startsWith(root.path + File.separator) && file.isFile
    }

    fun restartForDemo(activity: Activity, intent: Intent): Boolean =
        demo.getOrNull()?.restartIfModeChanges(activity, intent) ?: false

    fun demoApplied() {
        _demoStack.value = null
    }

    fun cancelLaunch() = launcher.cancel()
    fun tryNextMode() = launcher.tryNextMode()
    fun keepWaiting() = launcher.keepWaiting()
    fun stopHung() = launcher.stopHung()
    fun consumeLaunch() = launcher.consume()
    fun closeRunningGame() = launcher.closeRunningGame()

    fun resumeRunningGame() = launcher.resumeRunningGame()
    fun keepRunningGame() = launcher.keepRunningGame()

    fun playAnyway(choice: LaunchState.LowMemory) {
        launcher.consume()
        launcher.play(choice.instanceId, choice.accountId, choice.quickPlay, acceptLowMemory = true)
    }

    fun playAs(choice: LaunchState.ChooseAccount, account: Account) {
        launcher.consume()
        launcher.play(choice.instanceId, account.id, choice.quickPlay)
    }
}
