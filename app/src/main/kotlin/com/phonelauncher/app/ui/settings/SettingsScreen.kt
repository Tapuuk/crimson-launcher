package com.phonelauncher.app.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.text.gameTimeText
import com.phonelauncher.app.ui.text.megabytesText
import kotlin.math.roundToInt

class SettingsActions(
    val onBack: () -> Unit,
    val onLicenses: () -> Unit,
    val onFollowSystem: (Boolean) -> Unit,
    val onFpsOverlay: (Boolean) -> Unit,
    val onKeepSessions: (Int) -> Unit,
    val onKeepMb: (Int) -> Unit,
    val onCleanUp: () -> Unit,
    val onClearCache: () -> Unit,
    val onIgnoreNotch: (Boolean) -> Unit = {},
    val onDefaults: () -> Unit = {},
    val onUploadName: (Boolean) -> Unit = {},
    val onSuggestPackUpdate: (Boolean) -> Unit = {},
    val onRecordGameTime: (Boolean) -> Unit = {},
    val onGameTimeInHours: (Boolean) -> Unit = {},
    val onLauncherLog: () -> Unit = {},
    val onPhoneOpened: () -> Unit = {},
)

@Composable
fun SettingsRoute(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onAddAccount: () -> Unit = {},
    onLicenses: () -> Unit,
    onDefaults: () -> Unit = {},
    onLauncherLog: () -> Unit = {},
    links: SettingsLinks = SettingsLinks(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            snackbar.showSnackbar(
                when (e) {
                    is SettingsEvent.CleanedSessions -> res.getQuantityString(R.plurals.settings_cleaned, e.count, e.count)
                    SettingsEvent.CacheCleared -> res.getString(R.string.settings_cache_cleared)
                },
            )
        }
    }
    SettingsScreen(
        state,
        snackbar,
        SettingsActions(
            onBack = onBack,
            onLicenses = onLicenses,
            onFollowSystem = vm::setFollowSystem,
            onFpsOverlay = vm::setFpsOverlay,
            onKeepSessions = vm::setKeepSessions,
            onKeepMb = vm::setKeepMb,
            onCleanUp = vm::cleanUpSessions,
            onClearCache = vm::clearCache,
            onIgnoreNotch = vm::setIgnoreNotch,
            onDefaults = onDefaults,
            onUploadName = vm::setUploadKeepsPlayerName,
            onSuggestPackUpdate = vm::setSuggestPackUpdate,
            onRecordGameTime = vm::setRecordGameTime,
            onGameTimeInHours = vm::setGameTimeInHours,
            onLauncherLog = onLauncherLog,
            onPhoneOpened = vm::refreshFreeMemory,
        ),
        links,
    )
}

@Composable
fun SettingsScreen(state: SettingsUiState, snackbar: SnackbarHostState, actions: SettingsActions, links: SettingsLinks = SettingsLinks()) {
    PageScaffold(
        title = stringResource(R.string.settings_title),
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = Scale.WidePageMaxWidth).fillMaxSize(),
            ) {
                group(
                    "accounts", { stringResource(R.string.settings_accounts) }, first = true,
                    rows = listOf(manageAccountsRow(state.accounts.firstOrNull { it.id == state.activeId }, links)),
                )
                group(
                    "look", { stringResource(R.string.settings_look) },
                    rows = listOf(
                        GroupRow("crimson") { seg ->
                            SegmentedPickRow(
                                seg,
                                selected = !state.settings.followSystem,
                                headline = { Text(stringResource(R.string.settings_theme_crimson)) },
                                leading = { Badge(Icons.Filled.Palette, Tint.Primary) },
                                onClick = { actions.onFollowSystem(false) },
                            )
                        },
                        GroupRow("follow") { seg ->
                            SegmentedPickRow(
                                seg,
                                selected = state.settings.followSystem,
                                headline = { Text(stringResource(R.string.settings_follow_system)) },
                                leading = { Badge(Icons.Filled.PhoneAndroid, Tint.Tertiary) },
                                onClick = { actions.onFollowSystem(true) },
                            )
                        },
                    ),
                )
                group(
                    "playing", { stringResource(R.string.settings_playing) },
                    rows = listOf(
                        GroupRow("defaults") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.defaults_title),
                                body = stringResource(R.string.defaults_body),
                                leading = { Badge(Icons.Filled.Tune, Tint.Primary) },
                                onClick = actions.onDefaults,
                            )
                        },
                        GroupRow("fps") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_fps_overlay), state.settings.fpsOverlay, actions.onFpsOverlay,
                                leading = { Badge(Icons.Filled.Speed, Tint.Primary) },
                            )
                        },
                        GroupRow("suggestPackUpdate") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_suggest_pack_update), state.settings.suggestPackUpdate, actions.onSuggestPackUpdate,
                                leading = { Badge(Icons.Filled.Update, Tint.Primary) },
                            )
                        },
                        GroupRow("notch") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_ignore_notch), state.settings.ignoreNotch, actions.onIgnoreNotch,
                                body = stringResource(R.string.settings_ignore_notch_body),
                                leading = { Badge(Icons.Filled.Fullscreen, Tint.Primary) },
                            )
                        },
                    ),
                )
                group(
                    "gameTime", { stringResource(R.string.settings_game_time) },
                    rows = listOf(
                        GroupRow("total") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.settings_game_time_total),
                                body = stringResource(R.string.settings_game_time_total_body),
                                leading = { Badge(Icons.Filled.Timer, Tint.Tertiary) },
                                trailing = {
                                    Text(
                                        gameTimeText(state.totalPlayMs, inHours = state.settings.gameTimeInHours),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        },
                        GroupRow("record") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_game_time_record), state.settings.recordGameTime, actions.onRecordGameTime,
                                leading = { Badge(Icons.Filled.FiberManualRecord, Tint.Tertiary) },
                            )
                        },
                        GroupRow("hours") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_game_time_hours), state.settings.gameTimeInHours, actions.onGameTimeInHours,
                                leading = { Badge(Icons.Filled.Schedule, Tint.Tertiary) },
                            )
                        },
                    ),
                )
                group(
                    "logs", { stringResource(R.string.settings_logs) },
                    rows = listOf(
                        GroupRow("keep") { seg ->
                            SliderRow(seg, Icons.Filled.History, stringResource(R.string.settings_keep_sessions_name), state.settings.keepSessions, 5..100, 5, actions.onKeepSessions) {
                                pluralStringResource(R.plurals.settings_keep_sessions, it, it)
                            }
                        },
                        GroupRow("mb") { seg ->
                            SliderRow(seg, Icons.Filled.SdStorage, stringResource(R.string.settings_keep_mb_name), state.settings.keepSessionsMb, 100..2000, 100, actions.onKeepMb) {
                                stringResource(R.string.settings_keep_mb, it)
                            }
                        },
                        GroupRow("clean") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.settings_clean_up),
                                leading = { Badge(Icons.Filled.CleaningServices, Tint.Secondary) },
                                onClick = actions.onCleanUp,
                            )
                        },
                        GroupRow("uploadName") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.settings_upload_name), state.settings.uploadKeepsPlayerName, actions.onUploadName,
                                body = stringResource(R.string.settings_upload_name_body),
                                leading = { Badge(Icons.Filled.Badge, Tint.Secondary) },
                            )
                        },
                    ),
                )
                group("java", { stringResource(R.string.settings_java) }, rows = listOf(javaRow(links)))
                storage(state, actions.onClearCache)
                languageRow(links)?.let { group("language", { stringResource(R.string.settings_language) }, rows = listOf(it)) }
                group(
                    "about", { stringResource(R.string.settings_about) },
                    rows = listOfNotNull(
                        state.phone?.let { phone ->
                            GroupRow("phone") { seg ->
                                PhoneRow(
                                    seg, phone, state.freeMemBytes,
                                    summary = stringResource(
                                        R.string.settings_this_phone_body,
                                        "${phone.profile.manufacturer} ${phone.profile.model}",
                                        megabytesText((phone.profile.totalMemBytes / 1_048_576).toInt()),
                                        phone.profile.gpu?.renderer ?: "?",
                                    ),
                                    leading = { Badge(Icons.Filled.PhoneAndroid, Tint.Primary) },
                                    onOpen = actions.onPhoneOpened,
                                )
                            }
                        },
                        updatesRow(links),
                        GroupRow("launcherLog") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.settings_launcher_log),
                                leading = { Badge(Icons.AutoMirrored.Filled.Notes, Tint.Secondary) },
                                onClick = actions.onLauncherLog,
                            )
                        },
                        GroupRow("licenses") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.settings_licenses),
                                leading = { Badge(Icons.Filled.Description, Tint.Secondary) },
                                onClick = actions.onLicenses,
                            )
                        },
                    ),
                )
            }
        }
    }
}

private enum class Tint { Primary, Secondary, Tertiary }

@Composable
private fun Badge(icon: ImageVector, tint: Tint) {
    val c = MaterialTheme.colorScheme
    when (tint) {
        Tint.Primary -> IconBadge(icon, container = c.primaryContainer, content = c.onPrimaryContainer)
        Tint.Secondary -> IconBadge(icon, container = c.secondaryContainer, content = c.onSecondaryContainer)
        Tint.Tertiary -> IconBadge(icon, container = c.tertiaryContainer, content = c.onTertiaryContainer)
    }
}

@Composable
private fun SliderRow(
    seg: Seg,
    icon: ImageVector,
    name: String,
    value: Int,
    range: IntRange,
    step: Int,
    onDone: (Int) -> Unit,
    label: @Composable (Int) -> String,
) {
    fun snap(v: Float): Int = ((v / step).roundToInt() * step).coerceIn(range)
    var local by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val shown = snap(local)
    SegmentedBox(seg, contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.l, bottom = Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            Badge(icon, Tint.Secondary)
            // The slider below announces this line as its value.
            Text(label(shown), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).clearAndSetSemantics {})
        }
        LauncherSlider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = {
                val snapped = snap(local)
                local = snapped.toFloat()
                onDone(snapped)
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            name = name,
            valueText = label(shown),
            // No slider steps: 18 of them draw a row of dots. The value snaps on release and the label shows it live.
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}

private fun LazyListScope.storage(state: SettingsUiState, onClearCache: () -> Unit) {
    val use = state.storage
    val lines = listOf(
        Triple(R.string.settings_storage_games, Icons.Filled.SportsEsports, use?.gamesBytes),
        Triple(R.string.settings_storage_files, Icons.Filled.Folder, use?.gameFilesBytes),
        Triple(R.string.settings_storage_sessions, Icons.Filled.History, use?.sessionsBytes),
        Triple(R.string.settings_storage_cache, Icons.Filled.Download, use?.cacheBytes),
    )
    group(
        "storage", { stringResource(R.string.settings_storage) },
        rows = lines.map { (label, icon, bytes) ->
            GroupRow(label.toString()) { seg ->
                val context = LocalContext.current
                SegmentedRow(
                    seg, stringResource(label),
                    leading = { Badge(icon, Tint.Tertiary) },
                    trailing = {
                        Text(
                            bytes?.let { Formatter.formatShortFileSize(context, it) } ?: "…",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        } + GroupRow("clear") { seg ->
            SegmentedRow(
                seg, stringResource(R.string.settings_clear_cache),
                leading = { Badge(Icons.Filled.DeleteSweep, Tint.Primary) },
                onClick = onClearCache,
            )
        },
    )
}
