package com.phonelauncher.app.ui.settings

import android.app.LocaleConfig
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.AccountHead
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.update.UpdateState
import com.phonelauncher.app.update.update
import com.phonelauncher.core.model.Account

/** Entry rows into the Accounts, Java and Language settings, which live on their own pages and dialogs. */
class SettingsLinks(
    val onManageAccounts: () -> Unit = {},
    val onJava: () -> Unit = {},
    val languages: Boolean = false,
    /** The updater's state; null hides the Check for updates row. */
    val update: UpdateState? = null,
    val onCheckUpdates: () -> Unit = {},
)

/** True when the app ships more than one language; Android 13+ keeps a per-app choice in system settings. */
fun hasLanguageChoice(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (LocaleConfig(context).supportedLocales?.size() ?: 0) > 1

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
    GroupRow("updates") { seg ->
        val current = BuildConfig.VERSION_NAME
        SegmentedRow(
            seg, stringResource(R.string.update_check),
            body = when (state) {
                UpdateState.Checking -> stringResource(R.string.update_checking)
                UpdateState.CheckFailed -> stringResource(R.string.update_check_failed)
                UpdateState.Idle, UpdateState.UpToDate -> stringResource(R.string.update_up_to_date, current)
                else -> state.update?.let { stringResource(R.string.update_version, it.versionName) }
            },
            leading = {
                IconBadge(Icons.Filled.SystemUpdate, container = MaterialTheme.colorScheme.secondaryContainer, content = MaterialTheme.colorScheme.onSecondaryContainer)
            },
            onClick = links.onCheckUpdates,
        )
    }
}
