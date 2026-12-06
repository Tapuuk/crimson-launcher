package com.phonelauncher.app.ui.instance.worlds

import androidx.compose.animation.AnimatedContent
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.motion.AppMotion
import androidx.compose.material.icons.filled.SaveAlt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.instance.pages.PageFab
import com.phonelauncher.app.ui.instance.pages.PageOverflow
import com.phonelauncher.app.ui.instance.pages.rememberFabVisibility
import com.phonelauncher.app.ui.instance.pages.rememberOpenFolder
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.components.rememberHideSheet
import com.phonelauncher.app.ui.instance.pages.ConfirmDialog
import com.phonelauncher.app.ui.instance.pages.JoinButton
import com.phonelauncher.app.ui.instance.pages.LeadingImage
import com.phonelauncher.app.ui.instance.pages.TextDialog
import com.phonelauncher.app.ui.instance.pages.relativeTime
import com.phonelauncher.app.ui.instance.pages.rememberImage
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.content.worlds.GameMode
import com.phonelauncher.content.worlds.WorldBackup
import com.phonelauncher.content.worlds.WorldInfo
import com.phonelauncher.content.worlds.WorldStore
import kotlinx.coroutines.launch

@Composable
fun WorldsContent(vm: WorldsViewModel, onBack: () -> Unit, onDataPacks: () -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    val context = LocalContext.current
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        onPauseOrDispose {}
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            val text = when (e) {
                is WorldsEvent.Deleted -> res.getString(R.string.world_deleted, e.name)
                is WorldsEvent.Renamed -> res.getString(R.string.world_renamed, e.name)
                is WorldsEvent.Copied -> res.getString(R.string.world_copied, e.name)
                is WorldsEvent.BackedUp -> res.getString(R.string.world_backed_up, e.name)
                is WorldsEvent.Saved -> res.getString(R.string.world_saved, e.name)
                is WorldsEvent.Restored -> res.getString(R.string.world_restored, e.name)
                is WorldsEvent.Imported -> res.getString(R.string.world_imported, e.name)
                is WorldsEvent.IconReset -> res.getString(R.string.world_icon_reset, e.name)
                WorldsEvent.ImportFailed -> res.getString(R.string.world_import_failed)
                WorldsEvent.Failed -> res.getString(R.string.world_action_failed)
                WorldsEvent.NoSpace -> res.getString(R.string.pages_no_space)
                WorldsEvent.TooBigToBackUp -> res.getString(R.string.world_too_big_to_back_up)
                is WorldsEvent.Busy -> res.getString(if (e.gameRunning) R.string.pages_game_running else R.string.content_instance_busy)
                is WorldsEvent.ShareReady -> {
                    if (!Share.file(context, e.file)) res.getString(R.string.world_action_failed) else null
                }
            }
            text?.let { launch { snackbar.showSnackbar(it) } }
        }
    }
    val saveBackup = rememberWorldSaver(vm::saveBackup)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.import(it.toString()) } }
    WorldsScreen(
        state = state,
        snackbar = snackbar,
        onBack = onBack,
        onAdd = { pick.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
        onOpenFolder = rememberOpenFolder(vm.folder, snackbar),
        actions = WorldActions(
            join = vm::join,
            rename = vm::rename,
            copy = vm::copy,
            delete = vm::delete,
            backup = vm::backup,
            saveBackup = saveBackup,
            share = vm::share,
            restore = vm::restore,
            deleteBackup = vm::deleteBackup,
            resetIcon = vm::resetIcon,
            openDataPacks = { vm.pickDataPacks(it); onDataPacks() },
        ),
    )
}

/**
 * Asks where to save a world's backup, then hands [onPicked] the world's folder and the file. The folder is kept
 * as saved state, so a file picked after Android recreated the activity is still written.
 */
@Composable
internal fun rememberWorldSaver(onPicked: (folder: String, uri: String) -> Unit): (WorldInfo) -> Unit {
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val folder = saving
        if (uri != null && folder != null) onPicked(folder, uri.toString())
        saving = null
    }
    return { w ->
        saving = w.folder
        save.launch(SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date()) + "_" + w.folder + ".zip")
    }
}

class WorldActions(
    val join: (WorldInfo) -> Unit,
    val rename: (WorldInfo, String) -> Unit,
    val copy: (WorldInfo, String) -> Unit,
    val delete: (WorldInfo) -> Unit,
    val backup: (WorldInfo) -> Unit,
    val saveBackup: (WorldInfo) -> Unit,
    val share: (WorldInfo) -> Unit,
    val restore: (WorldBackup) -> Unit,
    val deleteBackup: (WorldBackup) -> Unit,
    val resetIcon: (WorldInfo) -> Unit = {},
    val openDataPacks: (WorldInfo) -> Unit = {},
)

private enum class WorldDialogKind { RENAME, COPY, DELETE, RESTORE, DELETE_BACKUP }
private enum class WorldsPhase { Loading, Empty, List }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WorldsScreen(state: WorldsUiState, snackbar: SnackbarHostState, onBack: () -> Unit, onAdd: () -> Unit, actions: WorldActions, onOpenFolder: () -> Unit = {}) {
    val (fabScroll, fabVisible) = rememberFabVisibility()
    val launchCard = LocalLaunchCardHeight.current
    var openFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var backupsOpen by rememberSaveable { mutableStateOf(false) }
    var dialogKind by rememberSaveable { mutableStateOf<WorldDialogKind?>(null) }
    var dialogKey by rememberSaveable { mutableStateOf<String?>(null) }
    val open = openFolder?.let { folder -> state.worlds.firstOrNull { it.folder == folder } }
    val showDialog = { kind: WorldDialogKind, key: String ->
        dialogKind = kind
        dialogKey = key
    }
    val closeDialog = {
        dialogKind = null
        dialogKey = null
    }
    val showFab = !state.loading && state.worlds.isNotEmpty() && fabVisible
    val fabPad = if (showFab) Scale.FabSnackbarOffset else 0.dp
    PageScaffold(
        title = stringResource(R.string.page_worlds),
        subtitle = state.instanceName.ifEmpty { null },
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = launchCard + fabPad)) },
        actions = {
            PageOverflow(
                listOf(
                    MenuEntry(stringResource(R.string.world_backups), Icons.Filled.History) { backupsOpen = true },
                    MenuEntry(stringResource(R.string.pages_open_folder), Icons.Filled.FolderOpen, onClick = onOpenFolder),
                ),
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val phase = when {
                state.loading -> WorldsPhase.Loading
                state.worlds.isEmpty() -> WorldsPhase.Empty
                else -> WorldsPhase.List
            }
            val swap = AppMotion.fadeThrough()
            AnimatedContent(phase, transitionSpec = { swap }, label = "worldsPhase", modifier = Modifier.fillMaxSize()) { p ->
                when (p) {
                    WorldsPhase.Loading -> LoadingBox()
                    WorldsPhase.Empty -> EmptyState(
                        Icons.Filled.Public,
                        stringResource(R.string.worlds_empty_title),
                        stringResource(R.string.worlds_empty_body),
                        actionLabel = stringResource(R.string.pages_add),
                        onAction = onAdd,
                    )
                    WorldsPhase.List -> LazyColumn(
                        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = Scale.FabClearance + launchCard),
                        verticalArrangement = Arrangement.spacedBy(SegmentGap),
                        modifier = Modifier.fillMaxSize().nestedScroll(fabScroll),
                    ) {
                        group("worlds", header = null, rows = state.worlds.map { w ->
                            GroupRow(w.folder) { seg -> WorldRow(w, seg, state.canJoin, onJoin = { actions.join(w) }, onOpen = { openFolder = w.folder }) }
                        })
                    }
                }
            }
            if (state.busy) LinearWavyProgressIndicator(Modifier.align(Alignment.TopCenter).padding(horizontal = PageMargin))
            if (!state.loading && state.worlds.isNotEmpty()) {
                PageFab(
                    text = stringResource(R.string.pages_add),
                    icon = Icons.Filled.Add,
                    visible = fabVisible,
                    onClick = onAdd,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = launchCard).padding(PageMargin),
                )
            }
        }
    }
    open?.let { w ->
        WorldSheet(
            world = w,
            canJoin = state.canJoin,
            onDismiss = { openFolder = null },
            onJoin = { actions.join(w) },
            onRename = { showDialog(WorldDialogKind.RENAME, w.folder) },
            onCopy = { showDialog(WorldDialogKind.COPY, w.folder) },
            onDataPacks = { actions.openDataPacks(w) },
            onResetIcon = { actions.resetIcon(w) },
            onBackup = { actions.backup(w) },
            onSaveBackup = { actions.saveBackup(w) },
            onShare = { actions.share(w) },
            onDelete = { showDialog(WorldDialogKind.DELETE, w.folder) },
            snackbar = snackbar,
        )
    }
    if (backupsOpen) {
        BackupsSheet(
            state.backups,
            onDismiss = { backupsOpen = false },
            onRestore = { showDialog(WorldDialogKind.RESTORE, it.file.path) },
            onDelete = { showDialog(WorldDialogKind.DELETE_BACKUP, it.file.path) },
        )
    }
    when (dialogKind) {
        WorldDialogKind.RENAME -> state.worlds.firstOrNull { it.folder == dialogKey }?.let { w ->
            TextDialog(
                title = stringResource(R.string.pages_rename),
                label = stringResource(R.string.world_name),
                initial = w.name,
                confirm = stringResource(R.string.pages_rename),
                onConfirm = { actions.rename(w, it); closeDialog() },
                onDismiss = closeDialog,
            )
        }
        WorldDialogKind.COPY -> state.worlds.firstOrNull { it.folder == dialogKey }?.let { w ->
            TextDialog(
                title = stringResource(R.string.pages_copy),
                label = stringResource(R.string.world_name),
                initial = stringResource(R.string.world_copy_name, w.name),
                confirm = stringResource(R.string.pages_copy),
                onConfirm = { actions.copy(w, it); closeDialog() },
                onDismiss = closeDialog,
            )
        }
        WorldDialogKind.DELETE -> state.worlds.firstOrNull { it.folder == dialogKey }?.let { w ->
            ConfirmDialog(
                title = stringResource(R.string.pages_delete_title, w.name),
                body = stringResource(R.string.world_delete_body),
                confirm = stringResource(R.string.pages_delete),
                onConfirm = { actions.delete(w); closeDialog() },
                onDismiss = closeDialog,
            )
        }
        WorldDialogKind.RESTORE -> state.backups.firstOrNull { it.file.path == dialogKey }?.let { b ->
            ConfirmDialog(
                title = stringResource(R.string.world_restore),
                body = stringResource(R.string.world_restore_body, b.worldFolder) +
                    if (WorldStore.droppedByRestore(state.backups, b, state.worlds.any { it.folder == WorldStore.safeFolderName(b.worldFolder) }).isEmpty()) ""
                    else " " + stringResource(R.string.world_restore_drops_oldest, WorldStore.KEEP_BACKUPS),
                confirm = stringResource(R.string.world_restore),
                onConfirm = { actions.restore(b); closeDialog() },
                onDismiss = closeDialog,
                destructive = false,
            )
        }
        WorldDialogKind.DELETE_BACKUP -> state.backups.firstOrNull { it.file.path == dialogKey }?.let { b ->
            ConfirmDialog(
                title = stringResource(R.string.pages_delete_title, b.file.name),
                body = stringResource(R.string.world_backup_delete_body),
                confirm = stringResource(R.string.pages_delete),
                onConfirm = { actions.deleteBackup(b); closeDialog() },
                onDismiss = closeDialog,
            )
        }
        null -> Unit
    }
}

@Composable
private fun modeName(mode: GameMode?): String? = when (mode) {
    GameMode.SURVIVAL -> stringResource(R.string.world_mode_survival)
    GameMode.CREATIVE -> stringResource(R.string.world_mode_creative)
    GameMode.ADVENTURE -> stringResource(R.string.world_mode_adventure)
    GameMode.SPECTATOR -> stringResource(R.string.world_mode_spectator)
    null -> null
}

@Composable
private fun worldLine(w: WorldInfo): String {
    if (!w.readable) return stringResource(R.string.world_unreadable)
    val mode = if (w.hardcore) stringResource(R.string.world_hardcore) else modeName(w.gameMode)
    val played = w.lastPlayedEpochMs?.let { stringResource(R.string.world_last_played, relativeTime(it)) }
    return listOfNotNull(mode, played).joinToString(" · ")
}

@Composable
private fun WorldRow(w: WorldInfo, seg: Seg, canJoin: Boolean, onJoin: () -> Unit, onOpen: () -> Unit) {
    val icon = rememberImage(w.icon, 64)
    SegmentedRow(
        seg = seg,
        headline = { Text(w.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supporting = { Text(worldLine(w), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leading = { LeadingImage(icon, Icons.Filled.Public) },
        trailing = if (canJoin && w.readable) ({ JoinButton(stringResource(R.string.join_named, w.name), onJoin) }) else null,
        onClick = onOpen,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WorldSheet(
    world: WorldInfo,
    canJoin: Boolean,
    onDismiss: () -> Unit,
    onJoin: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onDataPacks: () -> Unit,
    onResetIcon: () -> Unit,
    onBackup: () -> Unit,
    onSaveBackup: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val copiedText = stringResource(R.string.world_seed_copied)
    val icon = rememberImage(world.icon, 128)
    BrickSheet(onDismiss, verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = Space.l)) {
            LeadingImage(icon, Icons.Filled.Public, size = Scale.SheetIcon)
            Spacer(Modifier.width(Space.l))
            Column(Modifier.weight(1f)) {
                Text(world.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(worldLine(world), world.versionName?.let { stringResource(R.string.world_version, it) }, world.sizeBytes?.let { formatBytes(it) })
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                world.seed?.let { seed ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text(
                            stringResource(R.string.world_seed, seed.toString()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        RowButton(stringResource(R.string.world_copy_seed), {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("seed", seed.toString()))
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) scope.launch { snackbar.showSnackbar(copiedText) }
                        })
                    }
                }
            }
        }
        val rows = buildList {
            if (canJoin && world.readable) add(Triple(R.string.pages_join, Icons.Filled.PlayArrow, onJoin))
            if (world.readable) add(Triple(R.string.pages_rename, Icons.Filled.DriveFileRenameOutline, onRename))
            add(Triple(R.string.pages_copy, Icons.Filled.ContentCopy, onCopy))
            if (world.readable) add(Triple(R.string.world_data_packs, Icons.Filled.Extension, onDataPacks))
            if (world.icon != null) add(Triple(R.string.world_reset_icon, Icons.Filled.HideImage, onResetIcon))
            add(Triple(R.string.world_back_up, Icons.Filled.Archive, onBackup))
            add(Triple(R.string.world_save_backup, Icons.Filled.SaveAlt, onSaveBackup))
            add(Triple(R.string.share, Icons.Filled.Share, onShare))
            add(Triple(R.string.pages_delete, Icons.Filled.Delete, onDelete))
        }
        val hideAndRun = rememberHideAndRun()
        rows.forEachIndexed { i, (label, glyph, action) ->
            val destructive = label == R.string.pages_delete
            val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            SegmentedRow(
                seg = Seg(i, rows.size),
                headline = { Text(stringResource(label), color = color) },
                leading = { Icon(glyph, null, tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = { hideAndRun(action) },
            )
        }
        if (!canJoin) {
            Text(
                stringResource(R.string.world_join_needs_120),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.s),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupsSheet(backups: List<WorldBackup>, onDismiss: () -> Unit, onRestore: (WorldBackup) -> Unit, onDelete: (WorldBackup) -> Unit) {
    BrickSheet(onDismiss, title = stringResource(R.string.world_backups), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hideAndRun = rememberHideAndRun()
        if (backups.isEmpty()) {
            Text(
                stringResource(R.string.world_no_backups),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.l),
            )
        }
        backups.forEachIndexed { i, b ->
            SegmentedRow(
                seg = Seg(i, backups.size),
                headline = { Text(b.worldFolder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supporting = { Text(stringResource(R.string.world_backup_line, relativeTime(b.createdAtEpochMs).replaceFirstChar { it.uppercase() }, formatBytes(b.sizeBytes))) },
                leading = { Icon(Icons.Filled.Archive, null) },
                trailing = {
                    Row {
                        IconAction(Icons.Filled.Restore, stringResource(R.string.world_restore), { hideAndRun { onRestore(b) } }, place = IconPlace.Segment)
                        IconAction(Icons.Filled.Delete, stringResource(R.string.pages_delete), { onDelete(b) }, place = IconPlace.Segment)
                    }
                },
            )
        }
    }
}
