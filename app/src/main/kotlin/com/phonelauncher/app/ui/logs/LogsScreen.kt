package com.phonelauncher.app.ui.logs

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageTabs
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.instance.pages.FolderRef
import com.phonelauncher.app.ui.instance.pages.rememberOpenFolder
import com.phonelauncher.app.ui.motion.AppMotion
import kotlinx.coroutines.flow.MutableStateFlow

private enum class LogSource { GAME, LAUNCHER }
private enum class LogPhase { Loading, Waiting, Error, Empty, Ready }

/**
 * Prism's "Minecraft Log" page: the game's output, following a running game. With a [launcher] view model it
 * also offers the launcher's own log as a second source.
 */
@Composable
fun MinecraftLogRoute(vm: MinecraftLogViewModel, onBack: () -> Unit, onCrash: (String) -> Unit, launcher: LauncherLogViewModel? = null) {
    val name by vm.instanceName.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val gameView = rememberLogViewState()
    val launcherView = rememberLogViewState()
    val snackbar = remember { SnackbarHostState() }
    var source by rememberSaveable { mutableStateOf(LogSource.GAME) }
    LogEventEffect(vm.events, snackbar)
    if (launcher != null) LogEventEffect(launcher.events, snackbar)
    val launcherUi by (launcher?.state ?: remember { MutableStateFlow(LauncherLogUi()) }).collectAsStateWithLifecycle()
    val launcherBusy by (launcher?.busy ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val showLauncher = launcher != null && source == LogSource.LAUNCHER
    LogPage(
        title = stringResource(if (launcher != null) R.string.logs_title else R.string.logs_minecraft_log),
        instanceName = if (showLauncher) null else name,
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            if (showLauncher && launcher != null) {
                LogActions(
                    launcherView, launcherBusy, enabled = launcherUi.lines.isNotEmpty(), onCopy = launcher::copy, onShare = launcher::share, onUpload = launcher.upload::start,
                )
            } else {
                LogActions(
                    gameView, busy, enabled = live.lines.isNotEmpty(), onCopy = vm::copy, onShare = vm::share, onUpload = vm.upload::start,
                    extra = logFolderEntries(vm.folders, snackbar),
                )
            }
        },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (launcher != null) {
                PageTabs(
                    tabs = listOf(
                        Choice(LogSource.GAME, stringResource(R.string.logs_source_game)),
                        Choice(LogSource.LAUNCHER, stringResource(R.string.logs_source_launcher)),
                    ),
                    selected = source,
                    onSelect = { source = it },
                )
            }
            if (showLauncher) {
                val phase = when {
                    launcherUi.loading -> LogPhase.Loading
                    launcherUi.lines.isEmpty() -> LogPhase.Empty
                    else -> LogPhase.Ready
                }
                AnimatedContent(phase, transitionSpec = { swap }, label = "launcherLogTab", modifier = Modifier.weight(1f).fillMaxWidth()) { shown ->
                    when (shown) {
                        LogPhase.Loading -> LoadingBox()
                        LogPhase.Empty -> EmptyState(
                            Icons.AutoMirrored.Filled.Notes, stringResource(R.string.logs_launcher_empty_title), stringResource(R.string.logs_launcher_empty_body),
                        )
                        else -> LogBody(launcherUi.lines, launcherView, live = true, onCopyLine = { launcher?.copyLine(it) }, modifier = Modifier.fillMaxSize())
                    }
                }
            } else {
                if (!live.loading && (live.running || live.sessionStartedAtEpochMs != null)) SessionLine(live, onCrash)
                val phase = when {
                    live.loading -> LogPhase.Loading
                    live.lines.isEmpty() && live.running -> LogPhase.Waiting
                    live.lines.isEmpty() -> LogPhase.Empty
                    else -> LogPhase.Ready
                }
                AnimatedContent(phase, transitionSpec = { swap }, label = "gameLogTab", modifier = Modifier.weight(1f).fillMaxWidth()) { shown ->
                    when (shown) {
                        LogPhase.Loading -> LoadingBox()
                        LogPhase.Waiting -> LoadingBox(label = stringResource(R.string.logs_waiting))
                        LogPhase.Empty -> EmptyState(Icons.AutoMirrored.Filled.Notes, stringResource(R.string.logs_empty_title), stringResource(R.string.logs_empty_body))
                        else -> LogBody(live.lines, gameView, live = true, onCopyLine = vm::copyLine, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
    val upload by vm.upload.ui.collectAsStateWithLifecycle()
    LogUploadDialogs(upload, vm.upload::confirm, vm.upload::dismiss, vm.upload::retry)
    if (launcher != null) {
        val launcherUpload by launcher.upload.ui.collectAsStateWithLifecycle()
        LogUploadDialogs(launcherUpload, launcher.upload::confirm, launcher.upload::dismiss, launcher.upload::retry)
    }
}

/** The launcher's own log on its own, for the Settings entry that needs no instance. */
@Composable
fun LauncherLogRoute(launcher: LauncherLogViewModel, onBack: () -> Unit) {
    val ui by launcher.state.collectAsStateWithLifecycle()
    val busy by launcher.busy.collectAsStateWithLifecycle()
    val view = rememberLogViewState()
    val snackbar = remember { SnackbarHostState() }
    LogEventEffect(launcher.events, snackbar)
    LogPage(
        title = stringResource(R.string.settings_launcher_log),
        instanceName = null,
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            LogActions(view, busy, enabled = ui.lines.isNotEmpty(), onCopy = launcher::copy, onShare = launcher::share, onUpload = launcher.upload::start)
        },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val phase = when {
            ui.loading -> LogPhase.Loading
            ui.lines.isEmpty() -> LogPhase.Empty
            else -> LogPhase.Ready
        }
        AnimatedContent(phase, transitionSpec = { swap }, label = "launcherLogPhase", modifier = Modifier.fillMaxSize().padding(padding)) { shown ->
            when (shown) {
                LogPhase.Loading -> LoadingBox()
                LogPhase.Empty -> EmptyState(
                    Icons.AutoMirrored.Filled.Notes, stringResource(R.string.logs_launcher_empty_title), stringResource(R.string.logs_launcher_empty_body),
                )
                else -> LogBody(ui.lines, view, live = true, onCopyLine = launcher::copyLine, modifier = Modifier.fillMaxSize())
            }
        }
    }
    val upload by launcher.upload.ui.collectAsStateWithLifecycle()
    LogUploadDialogs(upload, launcher.upload::confirm, launcher.upload::dismiss, launcher.upload::retry)
}

/** Which game the log is from: the running one, or when the shown one started; a crashed one links to its crash screen. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SessionLine(live: LiveLog, onCrash: (String) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin + Space.xs, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (live.running) {
                Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape, modifier = Modifier.size(Space.s)) {}
                Spacer(Modifier.size(Space.s))
            }
            Text(
                when {
                    live.running -> stringResource(R.string.logs_running)
                    live.crashedSessionDir != null -> stringResource(R.string.logs_crashed, dateTime(context, live.sessionStartedAtEpochMs ?: 0))
                    else -> stringResource(R.string.logs_started, dateTime(context, live.sessionStartedAtEpochMs ?: 0))
                },
                style = MaterialTheme.typography.labelLarge,
                color = if (live.crashedSessionDir != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        live.crashedSessionDir?.let { dir ->
            SecondaryButton(stringResource(R.string.sessions_what_happened), { onCrash(dir) })
        }
    }
}

private fun dateTime(context: Context, epochMs: Long): String =
    DateUtils.formatDateTime(context, epochMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/** Open folder for logs/ and for crash-reports/, from [logFolders]. */
@Composable
private fun logFolderEntries(folders: List<FolderRef>, snackbar: SnackbarHostState): List<MenuEntry> {
    val (logs, crashes) = folders
    return listOf(
        MenuEntry(stringResource(R.string.logs_open_logs_folder), Icons.Filled.FolderOpen, onClick = rememberOpenFolder(logs, snackbar)),
        MenuEntry(stringResource(R.string.logs_open_crash_reports_folder), Icons.Filled.FolderOpen, onClick = rememberOpenFolder(crashes, snackbar)),
    )
}

/** Prism's "Other Logs" page: older logs and crash reports in the instance's logs/ and crash-reports/. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OtherLogsRoute(vm: OtherLogsViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val name by vm.instanceName.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    var confirmPath by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    val confirm = confirmPath?.let { p -> state.files.firstOrNull { it.path == p } }
    LogEventEffect(vm.events, snackbar, onDeleted = { snackbar.showSnackbar(res.getString(R.string.logs_deleted, it)) })
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose {}
    }
    val context = LocalContext.current
    val folderEntries = logFolderEntries(vm.folders, snackbar)
    val deletableCount = state.files.count { it.path != state.protectedPath }
    LogPage(
        title = stringResource(R.string.logs_other_logs),
        instanceName = name,
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, stringResource(R.string.logs_more), { menu = true })
                ExpressiveMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                    entries = folderEntries.map { e -> MenuEntry(e.text, e.icon) { menu = false; e.onClick() } } + listOfNotNull(
                        MenuEntry(stringResource(R.string.logs_delete_all), Icons.Filled.DeleteSweep, destructive = true) { menu = false; confirmAll = true }.takeIf { deletableCount > 0 },
                    ),
                )
            }
        },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val phase = when {
            state.loading -> LogPhase.Loading
            state.files.isEmpty() -> LogPhase.Empty
            else -> LogPhase.Ready
        }
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(phase, transitionSpec = { swap }, label = "otherLogsPhase", contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) { shown ->
                when (shown) {
                    LogPhase.Loading -> LoadingBox()
                    LogPhase.Empty -> EmptyState(Icons.Filled.FolderOpen, stringResource(R.string.logs_other_empty_title), stringResource(R.string.logs_other_empty_body))
                    else -> LazyColumn(
                        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Space.l + LocalLaunchCardHeight.current),
                        verticalArrangement = Arrangement.spacedBy(SegmentGap),
                        modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
                    ) {
                        itemsIndexed(state.files, key = { _, f -> f.path }) { i, f ->
                            val locked = f.path == state.protectedPath
                            SegmentedRow(
                                seg = Seg(i, state.files.size),
                                headline = { Text(f.name) },
                                supporting = {
                                    Text(stringResource(R.string.logs_file_detail, Formatter.formatShortFileSize(context, f.bytes), dateTime(context, f.modifiedEpochMs)))
                                },
                                leading = { Icon(fileIcon(f), null) },
                                trailing = {
                                    IconAction(
                                        Icons.Filled.Delete,
                                        stringResource(R.string.logs_delete_named, f.name),
                                        { confirmPath = f.path },
                                        place = IconPlace.Segment,
                                        enabled = !locked,
                                    )
                                },
                                onClick = { onOpen(f.path) },
                                modifier = with(AppMotion) { itemPlacement() },
                            )
                        }
                    }
                }
            }
        }
    }
    confirm?.let { f ->
        DeleteDialog(
            stringResource(R.string.logs_delete_title, f.name),
            stringResource(R.string.logs_delete_body),
            stringResource(R.string.logs_delete),
            onConfirm = { confirmPath = null; vm.delete(f) },
            onDismiss = { confirmPath = null },
        )
    }
    if (confirmAll && deletableCount > 0) {
        DeleteDialog(
            stringResource(R.string.logs_delete_all_title),
            pluralStringResource(R.plurals.logs_delete_all_body, deletableCount, deletableCount),
            stringResource(R.string.logs_delete_all),
            onConfirm = { confirmAll = false; vm.deleteAll() },
            onDismiss = { confirmAll = false },
        )
    }
}

private fun fileIcon(f: LogFiles.Entry) = when {
    f.path.startsWith("crash-reports/") -> Icons.Filled.BugReport
    f.name.endsWith(".gz") -> Icons.Filled.FolderZip
    else -> Icons.AutoMirrored.Filled.Notes
}

@Composable
private fun DeleteDialog(title: String, body: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    BrickDialog(
        onDismissRequest = onDismiss,
        icon = Icons.Filled.Delete,
        title = title,
        text = { Text(body) },
        confirmButton = { DialogButton(confirmLabel, onConfirm, destructive = true) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

/** One file from Other logs, unpacked when it is a `.gz`. */
@Composable
fun LogFileRoute(vm: LogFileViewModel, onBack: () -> Unit) {
    val name by vm.instanceName.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val canDelete by vm.canDelete.collectAsStateWithLifecycle()
    val view = rememberLogViewState()
    val snackbar = remember { SnackbarHostState() }
    var confirm by rememberSaveable { mutableStateOf(false) }
    LogEventEffect(vm.events, snackbar, onDeleted = { onBack() })
    LogPage(
        title = state.name,
        instanceName = name,
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            LogActions(
                view, busy, enabled = state.lines.isNotEmpty(), onCopy = vm::copy, onShare = vm::share, onUpload = vm.upload::start,
                extra = listOfNotNull(MenuEntry(stringResource(R.string.logs_delete), Icons.Filled.Delete, destructive = true) { confirm = true }.takeIf { canDelete }),
            )
        },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val phase = when {
            state.loading -> LogPhase.Loading
            state.error -> LogPhase.Error
            state.lines.isEmpty() -> LogPhase.Empty
            else -> LogPhase.Ready
        }
        AnimatedContent(phase, transitionSpec = { swap }, label = "logFilePhase", modifier = Modifier.fillMaxSize().padding(padding)) { shown ->
            when (shown) {
                LogPhase.Loading -> LoadingBox()
                LogPhase.Error -> EmptyState(Icons.Filled.FolderOpen, stringResource(R.string.error_title), stringResource(R.string.logs_open_failed), actionLabel = stringResource(R.string.try_again), onAction = vm::load)
                LogPhase.Empty -> EmptyState(Icons.AutoMirrored.Filled.Notes, stringResource(R.string.logs_file_empty_title), stringResource(R.string.logs_file_empty_body))
                else -> LogBody(state.lines, view, live = false, onCopyLine = vm::copyLine, modifier = Modifier.fillMaxSize())
            }
        }
    }
    if (confirm && canDelete) {
        DeleteDialog(
            stringResource(R.string.logs_delete_title, state.name),
            stringResource(R.string.logs_delete_body),
            stringResource(R.string.logs_delete),
            onConfirm = { confirm = false; vm.delete() },
            onDismiss = { confirm = false },
        )
    }
    val upload by vm.upload.ui.collectAsStateWithLifecycle()
    LogUploadDialogs(upload, vm.upload::confirm, vm.upload::dismiss, vm.upload::retry)
}
