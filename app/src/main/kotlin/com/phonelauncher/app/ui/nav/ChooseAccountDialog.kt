package com.phonelauncher.app.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.components.AccountHead
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.settings.accounts.accountKindText
import com.phonelauncher.core.model.Account

/** Play with no default account and no Play as: the player picks who plays this time. */
@Composable
fun ChooseAccountDialog(state: LaunchState.ChooseAccount, onPick: (Account) -> Unit, onDismiss: () -> Unit) {
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.launch_choose_account_title, state.instanceName),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                Text(stringResource(R.string.launch_choose_account_body), style = MaterialTheme.typography.bodyMedium)
                state.accounts.forEachIndexed { i, a ->
                    SegmentedRow(
                        seg = Seg(i, state.accounts.size),
                        headline = { Text(a.username) },
                        supporting = { Text(accountKindText(a, isDefault = false)) },
                        leading = { AccountHead(a) },
                        onClick = { onPick(a) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}
