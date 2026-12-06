package com.phonelauncher.app.ui.home

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.update.UpdateError
import com.phonelauncher.app.update.UpdateState
import com.phonelauncher.app.update.UpdateViewModel

@Composable
fun UpdateBanner(vm: UpdateViewModel, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(vm) {
        vm.resume()
        onPauseOrDispose {}
    }
    if (!ui.banner) return
    UpdateCard(
        ui.state,
        onUpdate = { startUpdate(context, vm, ui.state) },
        onLater = vm::dismiss,
        onAllow = { allowUpdates(context, vm) },
        modifier = modifier,
    )
}

/** Update pressed: reopens the system's install prompt when one is waiting, otherwise starts the update. */
fun startUpdate(context: Context, vm: UpdateViewModel, state: UpdateState) {
    val confirm = if (state is UpdateState.Installing) vm.confirmIntent() else null
    if (confirm != null) {
        runCatching { context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { vm.update() }
    } else {
        vm.update()
    }
}

fun allowUpdates(context: Context, vm: UpdateViewModel) {
    runCatching { context.startActivity(vm.permissionIntent()) }
}

@Composable
fun UpdateCard(state: UpdateState, onUpdate: () -> Unit, onLater: () -> Unit, onAllow: () -> Unit, modifier: Modifier = Modifier) {
    var why by rememberSaveable { mutableStateOf<UpdateError?>(null) }
    val version = (state as? UpdateState.Available)?.update?.versionName
    val failed = state as? UpdateState.Failed
    val title = stringResource(if (failed != null) R.string.update_failed else R.string.update_available)
    val body = when (state) {
        is UpdateState.Available -> stringResource(R.string.update_version, version.orEmpty())
        is UpdateState.NeedsPermission -> stringResource(R.string.update_allow_body)
        is UpdateState.Downloading -> state.progress?.let { stringResource(R.string.update_downloading, (it * 100).toInt()) }
            ?: stringResource(R.string.update_downloading_unknown)
        is UpdateState.Installing -> stringResource(R.string.update_installing)
        is UpdateState.Failed -> stringResource(errorText(state.error))
        else -> null
    }
    val busy = state is UpdateState.Downloading || (state is UpdateState.Installing && !state.canRecover)
    NoticeCard(
        Icons.Filled.SystemUpdate, title, modifier, body = body, tone = if (failed != null) Tone.Warning else Tone.Accent,
        actions = if (busy) null else {
            {
                if (failed?.error?.explained == true) InfoButton({ why = failed.error })
                RowButton(stringResource(R.string.update_later), onLater)
                if (state is UpdateState.NeedsPermission) RowButton(stringResource(R.string.update_allow), onAllow)
                else RowButton(stringResource(if (failed != null) R.string.try_again else R.string.update_action), onUpdate)
            }
        },
    )
    why?.let { UpdateWhySheet(it, onDismiss = { why = null }) }
}

/** Why a signer or digest refusal happened. */
@Composable
fun UpdateWhySheet(error: UpdateError, onDismiss: () -> Unit) {
    WhySheet(
        title = stringResource(errorText(error)),
        reasons = listOf(stringResource(if (error == UpdateError.OTHER_SIGNER) R.string.update_why_signer else R.string.update_why_digest)),
        onDismiss = onDismiss,
    )
}

/** Errors whose cause sits behind an info button. */
val UpdateError.explained: Boolean get() = this == UpdateError.OTHER_SIGNER || this == UpdateError.DIGEST_MISMATCH

internal fun errorText(e: UpdateError): Int = when (e) {
    UpdateError.OFFLINE -> R.string.update_error_offline
    UpdateError.GAME_RUNNING -> R.string.update_error_game
    UpdateError.DIGEST_MISMATCH -> R.string.update_error_digest
    UpdateError.OTHER_SIGNER -> R.string.update_error_signer
    UpdateError.INSTALL_FAILED -> R.string.update_error_install
}
