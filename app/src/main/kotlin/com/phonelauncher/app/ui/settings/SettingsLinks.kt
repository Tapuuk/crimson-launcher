package com.phonelauncher.app.ui.settings

import android.app.LocaleConfig
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.AccountHead
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.WavyProgress
import com.phonelauncher.app.ui.home.UpdateWhySheet
import com.phonelauncher.app.ui.home.errorText
import com.phonelauncher.app.ui.home.explained
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.update.UpdateError
import com.phonelauncher.app.update.UpdateState
import com.phonelauncher.app.update.update
import com.phonelauncher.core.model.Account
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Entry rows into the Accounts, Java and Language settings, which live on their own pages and dialogs. */
class SettingsLinks(
    val onManageAccounts: () -> Unit = {},
    val onJava: () -> Unit = {},
    val languages: Boolean = false,
    /** The updater's state; null hides the Check for updates row. */
    val update: UpdateState? = null,
    val onCheckUpdates: () -> Unit = {},
    /** A check is reading the release list; a known update stays visible meanwhile. */
    val updateChecking: Boolean = false,
    val onUpdate: () -> Unit = {},
    val onAllowUpdate: () -> Unit = {},
)

/** True when the app ships more than one language; Android 13+ keeps a per-app choice in system settings. */
fun hasLanguageChoice(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (LocaleConfig(context).supportedLocales?.size() ?: 0) > 1

/** Reads a value that never changes while the process lives once, off the main thread, and keeps it. */
class OnceOnIo<T : Any>(private val read: () -> T) {
    @Volatile
    var known: T? = null
        private set

    suspend fun get(io: CoroutineDispatcher = Dispatchers.IO): T = known ?: withContext(io) { read() }.also { known = it }
}

private var languageChoice: OnceOnIo<Boolean>? = null

/** [hasLanguageChoice], parsed from the app's locale config once per process and never on the main thread. */
fun languageChoice(context: Context): OnceOnIo<Boolean> =
    languageChoice ?: OnceOnIo { hasLanguageChoice(context.applicationContext) }.also { languageChoice = it }

fun manageAccountsRow(default: Account?, links: SettingsLinks) = GroupRow("manage-accounts") { seg ->
    SegmentedRow(
        seg, stringResource(R.string.accounts_manage),
        body = default?.username,
        leading = {
            if (default != null) AccountHead(default)
            else IconBadge(Icons.Filled.Person, container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer)
        },
        onClick = links.onManageAccounts,
    )
}

fun javaRow(links: SettingsLinks) = GroupRow("java-runtimes") { seg ->
    SegmentedRow(
        seg, stringResource(R.string.settings_java_runtimes),
        leading = {
            IconBadge(Icons.Filled.Coffee, container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer)
        },
        onClick = links.onJava,
    )
}

fun languageRow(links: SettingsLinks): GroupRow? = if (!links.languages) null else GroupRow("language") { seg ->
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    SegmentedRow(
        seg, stringResource(R.string.settings_language),
        body = locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) },
        leading = {
            IconBadge(Icons.Filled.Language, container = MaterialTheme.colorScheme.secondaryContainer, content = MaterialTheme.colorScheme.onSecondaryContainer)
        },
        onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            } catch (_: ActivityNotFoundException) {
            }
        },
    )
}

fun updatesRow(links: SettingsLinks): GroupRow? = links.update?.let { state ->
    GroupRow("updates") { seg -> UpdatesRow(seg, state, links) }
}

/** Check for updates, with the Update control sliding out under it while a newer build is known. */
@Composable
private fun UpdatesRow(seg: Seg, state: UpdateState, links: SettingsLinks) {
    val update = state.update
    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        SegmentedRow(
            seg, stringResource(R.string.update_check),
            body = when {
                links.updateChecking || state == UpdateState.Checking -> stringResource(R.string.update_checking)
                state == UpdateState.CheckFailed -> stringResource(R.string.update_check_failed)
                update != null -> stringResource(R.string.update_version, update.versionName)
                else -> stringResource(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
            },
            leading = {
                IconBadge(Icons.Filled.SystemUpdate, container = MaterialTheme.colorScheme.secondaryContainer, content = MaterialTheme.colorScheme.onSecondaryContainer)
            },
            onClick = links.onCheckUpdates,
        )
        AnimatedVisibility(update != null, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            SegmentedBox(Seg(1, 3)) {
                UpdateControl(state, links)
            }
        }
    }
}

@Composable
private fun ColumnScope.UpdateControl(state: UpdateState, links: SettingsLinks) {
    var why by rememberSaveable { mutableStateOf<UpdateError?>(null) }
    val note: @Composable (String) -> Unit = {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.fillMaxWidth()) {
        when (state) {
            is UpdateState.NeedsPermission -> {
                note(stringResource(R.string.update_allow_body))
                MainButton(stringResource(R.string.update_allow), onClick = links.onAllowUpdate, modifier = Modifier.fillMaxWidth())
            }
            is UpdateState.Downloading -> {
                note(
                    state.progress?.let { stringResource(R.string.update_downloading, (it * 100).toInt()) }
                        ?: stringResource(R.string.update_downloading_unknown),
                )
                WavyProgress(state.progress)
            }
            is UpdateState.Installing -> if (state.canRecover) {
                MainButton(stringResource(R.string.update_action), onClick = links.onUpdate, modifier = Modifier.fillMaxWidth(), icon = Icons.Filled.SystemUpdate)
            } else {
                MainButton(stringResource(R.string.update_installing), onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = false, busy = true)
            }
            is UpdateState.Failed -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(errorText(state.error)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.error.explained) InfoButton({ why = state.error })
                }
                MainButton(stringResource(R.string.try_again), onClick = links.onUpdate, modifier = Modifier.fillMaxWidth())
            }
            else -> MainButton(stringResource(R.string.update_action), onClick = links.onUpdate, modifier = Modifier.fillMaxWidth(), icon = Icons.Filled.SystemUpdate)
        }
    }
    why?.let { UpdateWhySheet(it, onDismiss = { why = null }) }
}
