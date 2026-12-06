package com.phonelauncher.app.ui.instance.packs

import android.content.res.Resources
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.AnimatedContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.ToggleOff
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import com.phonelauncher.core.model.Loader
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.instance.mods.VersionSheet
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.ui.browse.DataPackTargetRow
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.ProjectIcon
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.content.ContentListActions
import com.phonelauncher.app.ui.content.ContentPage
import com.phonelauncher.app.ui.content.ContentPageBars
import com.phonelauncher.app.ui.components.ToolbarIcon
import com.phonelauncher.app.ui.content.ToolbarFab
import com.phonelauncher.app.ui.content.contentPadding
import com.phonelauncher.app.ui.content.contentRows
import com.phonelauncher.app.ui.content.glyph
import com.phonelauncher.app.ui.content.title
import com.phonelauncher.app.ui.instance.pages.rememberOpenFolder
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.firstrun.openUrl
import com.phonelauncher.app.ui.motion.AppMotion

@Composable
fun PacksRoute(vm: PacksViewModel, onBack: () -> Unit, onDownload: (() -> Unit)?) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    LaunchedEffect(Unit) { vm.refresh() }
    val scope = rememberCoroutineScope()
    val pendingUndo by vm.pendingUndo.collectAsStateWithLifecycle()
    pendingUndo?.let { removed ->
        LaunchedEffect(removed) {
            snackbar.dismissInfo()
            showUndo(removed, vm, snackbar, res)
        }
    }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            snackbar.dismissInfo()
            scope.launch { show(e, vm, snackbar, res) }
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.addFiles(uris.map { it.toString() }) }
    val context = LocalContext.current
    PacksScreen(
        state = state,
        kind = vm.kind,
        snackbar = snackbar,
        actions = PacksActions(
            onBack = onBack,
            onAddFile = { pick.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
            onDownload = onDownload?.takeIf { vm.canDownload },
            onQuery = vm::setQuery,
            onToggle = vm::setEnabled,
            onSelect = vm::select,
            onSelectAll = vm::selectAll,
            onClearSelection = vm::clearSelection,
            onSetSelectedEnabled = vm::setSelectedEnabled,
            onRemoveSelected = vm::removeSelected,
            onRemove = { vm.remove(listOf(it)) },
            onMove = vm::move,
            onInstallLoader = vm::installLoader,
            onRetryLoader = vm::checkOffer,
            onDismissAskLoader = vm::dismissAskLoader,
            onOpenFolder = vm.folder?.let { rememberOpenFolder(it, snackbar) },
            onHomepage = { openUrl(context, it) },
            onCheck = vm::checkForUpdates.takeIf { vm.canCheckUpdates },
            onUpdateAll = { snackbar.dismissInfo(); vm.updateAll() },
            onUpdateSelected = { snackbar.dismissInfo(); vm.updateSelected() },
            onLock = vm::setLocked,
            onVersions = vm::openVersions,
            onCloseVersions = vm::closeVersions,
            onChangeVersion = vm::changeVersion,
            onDataPackTarget = vm::chooseDataPackTarget,
            onDataPackTargetsOpen = vm::refresh,
        ),
    )
}

/** Each message takes the place of the one showing, except a removal's Undo, which keeps its time. */
private suspend fun show(e: PacksEvent, vm: PacksViewModel, snackbar: SnackbarHostState, res: Resources) {
    when (e) {
        is PacksEvent.Removed -> showUndo(e, vm, snackbar, res)
        is PacksEvent.Added -> snackbar.showSnackbar(res.getQuantityString(R.plurals.content_added_packs, e.count, e.count))
        PacksEvent.Failed -> snackbar.showSnackbar(res.getString(R.string.content_failed))
        is PacksEvent.Busy -> snackbar.showSnackbar(res.getString(if (e.gameRunning) R.string.content_packs_game_running else R.string.content_instance_busy))
        is PacksEvent.LoaderFailed -> snackbar.showSnackbar(res.getString(R.string.content_shader_loader_install_failed, names(res, e.titles)))
        is PacksEvent.Checked -> snackbar.showSnackbar(
            if (e.found == 0) res.getString(R.string.content_no_pack_updates) else res.getQuantityString(R.plurals.content_updates, e.found, e.found),
        )
        PacksEvent.CheckFailed -> snackbar.showSnackbar(res.getString(R.string.content_check_failed))
        is PacksEvent.Updated -> snackbar.showSnackbar(
            listOfNotNull(
                res.getQuantityString(R.plurals.content_updated_packs, e.count, e.count),
                if (e.failed > 0) res.getQuantityString(R.plurals.content_update_failed, e.failed, e.failed) else null,
            ).joinToString(" "),
        )
        is PacksEvent.VersionChanged -> snackbar.showSnackbar(res.getString(R.string.content_version_changed, e.name, e.version))
        is PacksEvent.NotADataPack -> snackbar.showSnackbar(
            e.nestedIn?.let { res.getString(R.string.world_data_pack_too_deep, it) } ?: res.getString(R.string.world_not_a_data_pack),
        )
    }
}

private suspend fun showUndo(e: PacksEvent.Removed, vm: PacksViewModel, snackbar: SnackbarHostState, res: Resources) {
    // Leaving the page while this shows keeps the removal; the next visit purges the trash.
    val result = snackbar.showSnackbar(
        res.getQuantityString(R.plurals.content_removed_packs, e.count, e.count),
        actionLabel = res.getString(R.string.content_undo),
        duration = SnackbarDuration.Long,
    )
    if (result == SnackbarResult.ActionPerformed) vm.undo(e.batch) else vm.purge(e.batch)
}

private fun SnackbarHostState.dismissInfo() {
    currentSnackbarData?.takeIf { it.visuals.actionLabel == null }?.dismiss()
}

class PacksActions(
    val onBack: () -> Unit,
    val onAddFile: () -> Unit,
    val onDownload: (() -> Unit)?,
    val onQuery: (String) -> Unit,
    val onToggle: (String, Boolean) -> Unit,
    val onSelect: (String) -> Unit,
    val onSelectAll: () -> Unit,
    val onClearSelection: () -> Unit,
    val onSetSelectedEnabled: (Boolean) -> Unit,
    val onRemoveSelected: () -> Unit,
    val onRemove: (String) -> Unit,
    val onMove: (String, Boolean) -> Unit = { _, _ -> },
    val onInstallLoader: () -> Unit = {},
    val onRetryLoader: () -> Unit = {},
    val onDismissAskLoader: () -> Unit = {},
    /** Null where there is no folder to open yet. */
    val onOpenFolder: (() -> Unit)? = null,
    val onHomepage: (String) -> Unit = {},
    /** Null where packs have no updates to check. */
    val onCheck: (() -> Unit)? = null,
    val onUpdateAll: () -> Unit = {},
    val onUpdateSelected: () -> Unit = {},
    val onLock: (Set<String>, Boolean) -> Unit = { _, _ -> },
    val onVersions: (String) -> Unit = {},
    val onCloseVersions: () -> Unit = {},
    val onChangeVersion: (ModMetadata) -> Unit = {},
    val onDataPackTarget: (DataPackTarget) -> Unit = {},
    val onDataPackTargetsOpen: () -> Unit = {},
)

/** "Iris", "Iris and Sodium", "Iris, Sodium and Indium". */
fun names(res: android.content.res.Resources, titles: List<String>): String = when (titles.size) {
    0 -> ""
    1 -> titles[0]
    else -> res.getString(R.string.content_two_names, titles.dropLast(1).joinToString(", "), titles.last())
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PacksScreen(state: PacksUiState, kind: ContentKind, snackbar: SnackbarHostState, actions: PacksActions) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val addFile = stringResource(R.string.content_add_file)
    val download = stringResource(R.string.content_download)
    val single = state.packs.filter { it.pack.fileName in state.selected }.singleOrNull()
    val check = actions.onCheck
    val busy = state.busy
    val anyLocked = state.selected.any { state.isLocked(it) }
    val showEmpty = !state.loading && (state.dataPackTargets?.isEmpty() == true || state.packs.none { it.pack.fileName !in state.removing })
    ContentPage(
        bars = ContentPageBars(
            title = kind.title(),
            subtitle = state.instance?.name,
            onBack = actions.onBack,
            overflow = listOfNotNull(
                actions.onOpenFolder?.let { MenuEntry(stringResource(R.string.pages_open_folder), Icons.Filled.FolderOpen, onClick = it) },
            ),
            selectionActions = {
                if (state.selected.any { it in state.updates }) ToolbarIcon(Icons.Filled.SystemUpdateAlt, stringResource(R.string.content_update), actions.onUpdateSelected, enabled = !busy)
                val chosen = state.packs.filter { it.pack.fileName in state.selected }
                // A shader loader runs one pack, so Enable only makes sense for one at a time.
                val oneAtATime = kind == ContentKind.SHADER_PACKS && state.shaderLoader != null
                if (chosen.any { !it.pack.enabled } && (!oneAtATime || chosen.size == 1)) ToolbarIcon(Icons.Filled.ToggleOn, stringResource(R.string.content_enable), { actions.onSetSelectedEnabled(true) })
                if (chosen.any { it.pack.enabled }) ToolbarIcon(Icons.Filled.ToggleOff, stringResource(R.string.content_disable), { actions.onSetSelectedEnabled(false) })
                ToolbarIcon(Icons.Filled.Delete, stringResource(R.string.content_remove), actions.onRemoveSelected, enabled = !busy)
            },
            selectionOverflow = listOfNotNull(
                MenuEntry(stringResource(R.string.content_select_all), Icons.Filled.SelectAll, onClick = actions.onSelectAll),
                single?.takeIf { check != null && !busy && it.meta?.source == ModSource.MODRINTH && it.meta.projectId != null }?.let {
                    MenuEntry(stringResource(R.string.content_change_version), Icons.Filled.History) { actions.onVersions(it.pack.fileName) }
                },
                single?.homepage?.let { url -> MenuEntry(stringResource(R.string.content_view_homepage), Icons.AutoMirrored.Filled.OpenInNew) { actions.onHomepage(url) } },
                check?.let {
                    if (anyLocked) MenuEntry(stringResource(R.string.content_unlock_updates), Icons.Filled.LockOpen) { actions.onLock(state.selected, false) }
                    else MenuEntry(stringResource(R.string.content_lock_updates), Icons.Filled.Lock) { actions.onLock(state.selected, true) }
                },
            ),
            toolbar = if (showEmpty) null else {
                {
                    ToolbarIcon(Icons.Filled.FileOpen, addFile, actions.onAddFile)
                    if (check != null) ToolbarIcon(Icons.Filled.Update, stringResource(R.string.content_check_updates), check, enabled = !busy)
                }
            },
            fab = if (showEmpty) null else actions.onDownload?.let { d -> { ToolbarFab(Icons.Filled.Download, download, d) } },
        ),
        selected = state.selected.size,
        onClearSelection = actions.onClearSelection,
        query = state.query,
        onQuery = actions.onQuery,
        snackbar = snackbar,
        searchable = !showEmpty,
    ) { bottom ->
        val visible = state.visible
        val targets = state.dataPackTargets
        Column(Modifier.fillMaxSize()) {
            if (!targets.isNullOrEmpty()) {
                Column(Modifier.padding(horizontal = PageMargin).padding(bottom = Space.s)) {
                    DataPackTargetRow(targets, state.dataPackTarget, actions.onDataPackTarget, header = stringResource(R.string.datapack_world), onOpen = actions.onDataPackTargetsOpen)
                }
            }
            Box(Modifier.weight(1f)) { PacksList(state, kind, visible, bottom, actions) { open = it } }
        }
    }
    state.versionPick?.let { VersionSheet(it, actions.onCloseVersions, actions.onChangeVersion) }
    open?.let { key ->
        val row = state.packs.firstOrNull { it.pack.fileName == key }
        if (row == null) {
            open = null
        } else {
            PackSheet(
                row,
                kind,
                actions,
                state.gameFormat,
                order = state.order,
                onMove = { up -> actions.onMove(key, up) },
                onRemove = { actions.onRemove(key) }.takeIf { !state.busy },
                onDismiss = { open = null },
            )
        }
    }
    if (kind == ContentKind.SHADER_PACKS && state.askLoader) AskLoaderDialog(state, actions)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UpdateRow(state: PacksUiState, actions: PacksActions) {
    Column(Modifier.fillMaxWidth().padding(bottom = Space.s)) {
        val working = state.working
        if (state.busy) {
            Text(
                if (working.isNullOrEmpty()) stringResource(R.string.content_checking) else stringResource(R.string.content_working, working),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xs),
            )
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(vertical = Space.s))
        }
        if (state.updateCount > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.content_updates, state.updateCount, state.updateCount),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = Space.xs).weight(1f),
                )
                SecondaryButton(stringResource(R.string.content_update_all), actions.onUpdateAll, enabled = !state.busy)
            }
        }
    }
}

@Composable
private fun PacksList(state: PacksUiState, kind: ContentKind, visible: List<PackRow>, bottom: Dp, actions: PacksActions, onOpen: (String) -> Unit) {
    val disabledInGame = stringResource(R.string.world_data_pack_disabled_in_game)
    val phase = when {
        state.loading -> PacksPhase.Loading
        state.dataPackTargets?.isEmpty() == true -> PacksPhase.NoWorld
        state.packs.none { it.pack.fileName !in state.removing } -> PacksPhase.Empty
        visible.isEmpty() -> PacksPhase.NoResults
        else -> PacksPhase.List
    }
    val swap = AppMotion.fadeThrough()
    AnimatedContent(phase, transitionSpec = { swap }, label = "packsPhase", modifier = Modifier.fillMaxSize()) { p ->
        when (p) {
            PacksPhase.Loading -> LoadingBox()
            PacksPhase.NoWorld -> EmptyState(
                kind.glyph(),
                stringResource(R.string.content_empty_data_title),
                stringResource(R.string.datapack_no_world),
            )
            PacksPhase.Empty -> PacksEmpty(kind, state, actions, bottom)
            PacksPhase.NoResults -> EmptyState(
                Icons.Filled.SearchOff,
                stringResource(R.string.content_no_results),
                "",
                actionLabel = stringResource(R.string.content_clear_search),
                onAction = { actions.onQuery("") },
            )
            PacksPhase.List -> LazyColumn(
                contentPadding = contentPadding(bottom),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (kind == ContentKind.SHADER_PACKS && showsLoaderCard(state)) {
                    item(key = "loader", contentType = "loader") { ShaderLoaderCard(state, actions, Modifier.padding(bottom = Space.m)) }
                }
                if (state.busy || state.updateCount > 0) {
                    item(key = "status", contentType = "status") { UpdateRow(state, actions) }
                }
                contentRows(
                    visible.map { state.item(it, disabledInGame) },
                    kind,
                    state.selected,
                    ContentListActions(onToggle = actions.onToggle, onOpen = onOpen, onSelect = actions.onSelect, onWarning = onOpen),
                )
            }
        }
    }
}

private enum class PacksPhase { Loading, NoWorld, Empty, NoResults, List }

@Composable
private fun PacksEmpty(kind: ContentKind, state: PacksUiState, actions: PacksActions, bottom: Dp) {
    val body = when (kind) {
        ContentKind.SHADER_PACKS -> if (state.hasShaderMod || showsLoaderCard(state)) R.string.content_empty_shaders_body_generic else R.string.content_empty_shaders_body
        ContentKind.DATA_PACKS -> if (state.dataPackTarget is DataPackTarget.World) R.string.content_empty_data_world_body else R.string.content_empty_data_body
        else -> R.string.content_empty_resource_body
    }
    val title = when (kind) {
        ContentKind.SHADER_PACKS -> R.string.content_empty_shaders_title
        ContentKind.DATA_PACKS -> if (state.dataPackTarget is DataPackTarget.World) R.string.content_empty_data_world_title else R.string.content_empty_data_title
        else -> R.string.content_empty_resource_title
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (kind == ContentKind.SHADER_PACKS && showsLoaderCard(state)) {
            ShaderLoaderCard(state, actions, Modifier.padding(horizontal = PageMargin).padding(top = Space.xs))
        }
        EmptyState(
            kind.glyph(),
            stringResource(title),
            stringResource(body),
            modifier = Modifier.weight(1f),
            actionLabel = stringResource(if (actions.onDownload != null) R.string.content_download else R.string.content_add_file),
            onAction = actions.onDownload ?: actions.onAddFile,
            footer = {
                if (actions.onDownload != null) SecondaryButton(stringResource(R.string.content_add_file), actions.onAddFile)
                Spacer(Modifier.height(bottom))
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PackSheet(
    row: PackRow,
    kind: ContentKind,
    actions: PacksActions,
    gameFormat: Int?,
    order: List<String>,
    onMove: (Boolean) -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    BrickSheet(onDismiss) {
        val hideAndRun = rememberHideAndRun()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            if (row.icon != null) {
                Image(row.icon, null, contentScale = ContentScale.Crop, modifier = Modifier.size(Scale.SheetIcon).clip(MaterialTheme.shapes.large))
            } else if (row.meta?.iconUrl != null) {
                ProjectIcon(row.meta.iconUrl, kind.glyph(), size = Scale.SheetIcon)
            } else {
                IconBadge(kind.glyph(), shape = MaterialTheme.shapes.large, size = Scale.SheetIcon)
            }
            Column(Modifier.weight(1f)) {
                Text(row.pack.name, style = MaterialTheme.typography.titleLargeEmphasized)
                Text(
                    listOfNotNull(row.meta?.version, row.pack.fileName, row.pack.sizeBytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        row.pack.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        if (row.incompatible && gameFormat != null) {
            val range = row.pack.formats?.rangeFor(gameFormat)
            val made = range?.let { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" }.orEmpty()
            BrickCard(tone = Tone.Error) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Icon(Icons.Filled.Warning, null)
                    Text(stringResource(R.string.content_pack_incompatible, made, gameFormat), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        val at = order.indexOf(row.pack.fileName)
        if (kind == ContentKind.RESOURCE_PACKS && at >= 0 && order.size > 1) {
            Text(stringResource(R.string.content_pack_order), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                SecondaryButton(stringResource(R.string.content_move_up), { onMove(true) }, Modifier.weight(1f), icon = Icons.Filled.ArrowUpward, enabled = at > 0)
                SecondaryButton(stringResource(R.string.content_move_down), { onMove(false) }, Modifier.weight(1f), icon = Icons.Filled.ArrowDownward, enabled = at < order.size - 1)
            }
        }
        row.homepage?.let { url ->
            SecondaryButton(stringResource(R.string.content_view_homepage), { actions.onHomepage(url) }, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Filled.OpenInNew)
        }
        SecondaryButton(stringResource(R.string.content_remove), { onRemove?.let(hideAndRun) }, Modifier.fillMaxWidth(), icon = Icons.Filled.Delete, enabled = onRemove != null, destructive = true)
    }
}

/** Hidden while it can't be told whether a shader loader is on. */
private fun showsLoaderCard(state: PacksUiState) = state.instance != null && (state.shaderLoader != null || !state.hasShaderMod)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ShaderLoaderCard(state: PacksUiState, actions: PacksActions, modifier: Modifier = Modifier) {
    val res = LocalResources.current
    val loader = state.shaderLoader
    val installing = state.installing
    val offer = state.offer
    val vanilla = state.instance?.loader == Loader.VANILLA
    BrickCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            IconBadge(Icons.Filled.WbSunny, shape = MaterialTheme.shapes.medium)
            Column(Modifier.weight(1f)) {
                Text(
                    if (loader != null) stringResource(R.string.content_shader_loader_on, loader.title) else stringResource(R.string.content_shader_loader_none),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                )
                val body = when {
                    loader != null -> stringResource(R.string.content_shader_loader_on_body)
                    vanilla -> stringResource(R.string.content_shader_loader_vanilla)
                    installing != null -> stringResource(R.string.content_shader_loader_installing, installing.current ?: names(res, (offer as? LoaderOffer.Ready)?.items.orEmpty().map { it.title }))
                    offer == LoaderOffer.None -> stringResource(R.string.content_shader_loader_unavailable)
                    offer == LoaderOffer.Failed -> stringResource(R.string.content_shader_loader_check_failed)
                    else -> stringResource(R.string.content_shader_loader_needed)
                }
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (loader == null && !vanilla) {
            when {
                installing != null -> LinearWavyProgressIndicator(
                    progress = { if (installing.total > 0) installing.done.toFloat() / installing.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                offer is LoaderOffer.Ready -> SecondaryButton(offerLabel(offer), actions.onInstallLoader, Modifier.fillMaxWidth(), icon = Icons.Filled.Download)
                offer == LoaderOffer.Failed -> SecondaryButton(stringResource(R.string.try_again), actions.onRetryLoader, Modifier.fillMaxWidth())
                offer == LoaderOffer.Checking -> LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AskLoaderDialog(state: PacksUiState, actions: PacksActions) {
    val offer = state.offer
    BrickDialog(
        onDismissRequest = actions.onDismissAskLoader,
        icon = Icons.Filled.WbSunny,
        title = stringResource(R.string.content_shader_loader_ask_title),
        text = { Text(stringResource(R.string.content_shader_loader_needed)) },
        confirmButton = {
            DialogButton(
                if (offer is LoaderOffer.Ready) offerLabel(offer) else stringResource(R.string.content_install),
                actions.onInstallLoader,
                enabled = offer is LoaderOffer.Ready,
            )
        },
        dismissButton = { DialogButton(stringResource(R.string.first_not_now), actions.onDismissAskLoader) },
    )
}

@Composable
private fun offerLabel(offer: LoaderOffer.Ready): String = offerLabel(LocalResources.current, offer)

/** "Install Iris and Sodium", "Enable Iris" when it's already in the mods folder, or "Install Iris and enable Sodium". */
internal fun offerLabel(res: android.content.res.Resources, offer: LoaderOffer.Ready): String {
    val (download, enable) = offer.items.partition { it.meta != null }
    val get = names(res, download.map { it.title })
    val on = names(res, enable.map { it.title })
    return when {
        download.isEmpty() -> res.getString(R.string.content_shader_loader_enable, on)
        enable.isEmpty() -> res.getString(R.string.content_shader_loader_install, get)
        else -> res.getString(R.string.content_shader_loader_install_enable, get, on)
    }
}
