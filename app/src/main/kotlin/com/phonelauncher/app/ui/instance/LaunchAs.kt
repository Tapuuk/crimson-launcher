package com.phonelauncher.app.ui.instance

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import com.phonelauncher.app.ui.components.PlaySplitButton
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** [accounts] are the ones the menu lists; [all] also has the offline players hidden while offline play is locked. */
data class LaunchAsState(val accounts: List<Account> = emptyList(), val defaultId: String? = null, val all: List<Account> = accounts) {
    /** The account Play starts [instance] as, decided the way Play decides it. */
    fun playingId(instance: Instance?): String? = (instance?.settings ?: InstanceSettings()).playingAccountId(all, defaultId)
}

@HiltViewModel
class LaunchAsViewModel @Inject constructor(
    accounts: AccountManager,
    private val launcher: LaunchController,
) : ViewModel() {
    /** Offline players only while offline play is unlocked, the same rule that lets them be created. */
    val state: StateFlow<LaunchAsState> = combine(accounts.accounts, accounts.active, accounts.offlineUnlocked) { list, active, unlocked ->
        LaunchAsState(list.filter { !it.isOffline || unlocked }, active?.id, list)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LaunchAsState())

    fun playAs(instanceId: String, account: Account) = launcher.play(instanceId, accountId = account.id)
}

/** The account menu's state and action, for any screen that hosts a Play button (the hub, Home's launch bar). */
class LaunchAs(val state: LaunchAsState, val onPlayAs: (Account) -> Unit)

/** Play with the Launch as menu, which checks the account Play uses for [instance]. Without [launchAs] the chevron is disabled and the button still plays. */
@Composable
fun LaunchAsPlayButton(label: String, onPlay: () -> Unit, launchAs: LaunchAs?, instance: Instance?, modifier: Modifier = Modifier, busy: Boolean = false, enabled: Boolean = true) {
    PlaySplitButton(
        label = label,
        onPlay = onPlay,
        accounts = launchAs?.state?.accounts.orEmpty(),
        defaultAccountId = launchAs?.state?.playingId(instance),
        onPlayAs = { launchAs?.onPlayAs?.invoke(it) },
        modifier = modifier,
        busy = busy,
        enabled = enabled,
    )
}

/** Launch-as and join-on-launch state, created by the nav graph so the instance screen stays free of view model lookups. */
class LaunchHooks(
    val launchAs: LaunchAs,
    val joinTargets: JoinTargets,
    val onLoadTargets: () -> Unit,
)
