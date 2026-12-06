package com.phonelauncher.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.AccountHead
import com.phonelauncher.app.ui.components.GroupedMenu
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.Scale

/** The top bar avatar: sign-in while there is no account, else a menu that picks the default account, which may be none. */
@Composable
internal fun AccountButton(state: HomeUiState, actions: HomeActions, onPick: (String) -> Unit) {
    val account = state.account
    if (account == null && state.accounts.isEmpty()) {
        IconAction(Icons.Outlined.AccountCircle, stringResource(R.string.sign_in), actions.onSignIn)
        return
    }
    var open by remember { mutableStateOf(false) }
    val label = account?.let { stringResource(R.string.home_accounts_button, it.username) } ?: stringResource(R.string.home_accounts_button_no_default)
    Box {
        IconAction(label, { open = true }) {
            if (account != null) AccountHead(account, Modifier.clip(CircleShape), size = Scale.RowIcon) else Icon(Icons.Outlined.AccountCircle, null)
        }
        val list = state.accounts.ifEmpty { listOfNotNull(account) }
        val defaultLabel = stringResource(R.string.accounts_default)
        val offlineLabel = stringResource(R.string.account_offline)
        val accounts = list.map { a ->
            val isDefault = a.id == account?.id
            MenuEntry(
                a.username,
                leading = { AccountHead(a, size = 28.dp) },
                trailing = when {
                    isDefault -> { { Icon(Icons.Filled.Check, defaultLabel, tint = MaterialTheme.colorScheme.primary) } }
                    a.isOffline -> { { Text(offlineLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false) } }
                    else -> null
                },
            ) { open = false; if (!isDefault) onPick(a.id) }
        }
        val manage = MenuEntry(stringResource(R.string.accounts_manage), Icons.Outlined.ManageAccounts) { open = false; actions.onManageAccounts() }
        GroupedMenu(expanded = open, onDismissRequest = { open = false }, groups = listOf(accounts, listOf(manage)))
    }
}
