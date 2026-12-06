package com.phonelauncher.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R

/**
 * While [busy], back (gesture or the top bar arrow, via the returned function) asks before leaving;
 * [onLeave] runs only once the user confirms. Otherwise back leaves at once.
 */
@Composable
fun confirmLeave(
    busy: Boolean,
    @StringRes title: Int = R.string.leave_install_title,
    @StringRes body: Int = R.string.leave_install_body,
    @StringRes keep: Int = R.string.leave_install_keep,
    onLeave: () -> Unit,
): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = busy) { asking = true }
    LaunchedEffect(busy) { if (!busy) asking = false }
    if (asking && busy) {
        BrickDialog(
            onDismissRequest = { asking = false },
            title = stringResource(title),
            text = { Text(stringResource(body)) },
            confirmButton = { DialogButton(stringResource(R.string.leave_install_stop), { asking = false; onLeave() }, destructive = true) },
            dismissButton = { DialogButton(stringResource(keep), { asking = false }) },
        )
    }
    return { if (busy) asking = true else onLeave() }
}
