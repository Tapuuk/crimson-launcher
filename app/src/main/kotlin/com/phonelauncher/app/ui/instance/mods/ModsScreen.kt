package com.phonelauncher.app.ui.instance.mods

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.export.ExportListDialog
import com.phonelauncher.app.ui.export.ExportListEffects
import com.phonelauncher.app.ui.export.ExportListViewModel
import com.phonelauncher.content.export.ModListFormat
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.components.rememberHideSheet
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.content.ContentListActions
import com.phonelauncher.app.ui.content.ContentPage
import com.phonelauncher.app.ui.content.ContentPageBars
import com.phonelauncher.app.ui.components.ToolbarIcon
import com.phonelauncher.app.ui.content.ToolbarFab
import com.phonelauncher.app.ui.content.contentPadding
import com.phonelauncher.app.ui.content.contentRows
import com.phonelauncher.app.ui.content.glyph
import com.phonelauncher.content.mods.lockKey
import com.phonelauncher.app.ui.firstrun.openUrl
import com.phonelauncher.app.ui.instance.FileImportHooks
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.ImportResult
import com.phonelauncher.app.ui.instance.ImportReviewSheet
import com.phonelauncher.app.ui.instance.pages.rememberOpenFolder
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.text.text
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource

class ModsActions(
    val onBack: () -> Unit,
    val onDownload: () -> Unit,
    val onOpenMod: (String, ModSource) -> Unit,
    /** Sources the app can open a project page for. */
    val sources: Set<ModSource> = setOf(ModSource.MODRINTH),
)

@Composable
fun ModsRoute(vm: ModsViewModel, importVm: FileImportViewModel, actions: ModsActions, listVm: ExportListViewModel? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val review by importVm.review.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm) { vm.refresh() }
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        onPauseOrDispose {}
    }
    listVm?.let { ExportListEffects(it) { message -> scope.launch { snackbar.showSnackbar(message) } } }
    LaunchedEffect(Unit) {
        importVm.result.collect { r ->
            vm.refresh()
            snackbar.showSnackbar(
                when (r) {
                    is ImportResult.Mods -> if (r.count < r.of) res.getString(R.string.browse_result_title, r.count, r.of) else res.getQuantityString(R.plurals.import_added_mods, r.count, r.count)
                    is ImportResult.Busy -> res.getString(if (r.gameRunning) R.string.content_game_running else R.string.content_instance_busy)
                    else -> res.getString(R.string.import_failed)
                },
            )
        }
    }
    val pendingUndo by vm.pendingUndo.collectAsStateWithLifecycle()
    pendingUndo?.let { removed ->
        val batch = removed.batch ?: return@let
        LaunchedEffect(removed) {
            // Leaving the page while this shows keeps the removal; the next visit purges the trash.
            val text = res.getQuantityString(R.plurals.content_removed_mods, removed.count, removed.count)
            val r = snackbar.showSnackbar(text, actionLabel = res.getString(R.string.content_undo), duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) vm.undo(batch) else vm.purge(batch)
        }
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is ModsEvent.Removed -> launch { snackbar.showSnackbar(res.getQuantityString(R.plurals.content_removed_mods, e.count, e.count)) }
                is ModsEvent.Checked -> launch {
                    snackbar.showSnackbar(
                        if (e.found == 0) res.getString(R.string.content_no_updates) else res.getQuantityString(R.plurals.content_updates, e.found, e.found),
                    )
                }
                ModsEvent.CheckFailed -> launch { snackbar.showSnackbar(res.getString(R.string.content_check_failed)) }
                is ModsEvent.Updated -> launch {
                    snackbar.showSnackbar(
                        listOfNotNull(
                            res.getQuantityString(R.plurals.content_updated, e.count, e.count),
                            if (e.wontWork > 0) res.getQuantityString(R.plurals.content_update_wont_work, e.wontWork, e.wontWork) else null,
                            if (e.failed > 0) res.getQuantityString(R.plurals.content_update_failed, e.failed, e.failed) else null,
                        ).joinToString(" "),
                    )
                }
                ModsEvent.DepsOk -> launch { snackbar.showSnackbar(res.getString(R.string.content_deps_ok)) }
                ModsEvent.DepsCheckFailed -> launch { snackbar.showSnackbar(res.getString(R.string.content_deps_check_failed)) }
                is ModsEvent.DepsInstalled -> launch {
                    snackbar.showSnackbar(
                        if (e.failed.isEmpty()) res.getQuantityString(R.plurals.content_deps_installed, e.count, e.count)
                        else res.getString(R.string.content_deps_failed, e.failed.joinToString()),
                    )
                }
                is ModsEvent.VersionChanged -> launch { snackbar.showSnackbar(res.getString(R.string.content_version_changed, e.name, e.version)) }
                is ModsEvent.MetadataReset -> launch { snackbar.showSnackbar(res.getQuantityString(R.plurals.content_metadata_reset, e.count, e.count)) }
                ModsEvent.Failed -> launch { snackbar.showSnackbar(res.getString(R.string.content_failed)) }
                is ModsEvent.Busy -> launch { snackbar.showSnackbar(res.getString(if (e.gameRunning) R.string.content_game_running else R.string.content_instance_busy)) }
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> importVm.pickedMods(uris.map { it.toString() }) }
    ModsScreen(
        state = state,
        snackbar = snackbar,
        actions = actions,
        handlers = ModsHandlers(
            onAddFile = { pick.launch(arrayOf("application/java-archive", "application/x-java-archive", "application/octet-stream", "application/zip")) },
            onQuery = vm::setQuery,
            onToggle = vm::setEnabled,
            onSelect = vm::select,
            onSelectAll = vm::selectAll,
            onClearSelection = vm::clearSelection,
            onToggleSelected = vm::toggleSelected,
            onRemoveSelected = vm::removeSelected,
            onRemove = { vm.remove(listOf(it)) },
            onCheck = vm::checkForUpdates,
            onUpdateAll = vm::updateAll,
            onUpdateSelected = vm::updateSelected,
            onLock = vm::setLocked,
            onOnlyWarnings = vm::setOnlyWarnings,
            onOnlyUpdates = vm::setOnlyUpdates,
            onVersions = vm::openVersions,
            onCloseVersions = vm::closeVersions,
            onChangeVersion = vm::changeVersion,
            onVerify = vm::verifyDependencies,
            onCloseDeps = vm::closeDeps,
            onInstallDeps = vm::installDeps,
            onHomepage = { openUrl(context, it) },
            onExport = listVm?.let { it::export },
            onOpenFolder = rememberOpenFolder(vm.folder, snackbar),
            onOpenConfigs = rememberOpenFolder(vm.configFolder, snackbar),
            onResetMetadata = vm::resetMetadata,
        ),
    )
    review?.let { ImportReviewSheet(it, FileImportHooks(it, onPick = {}, onToggle = importVm::toggle, onAdd = importVm::addChosen, onDismiss = importVm::dismiss)) }
}

class ModsHandlers(
    val onAddFile: () -> Unit,
    val onQuery: (String) -> Unit,
    val onToggle: (String, Boolean) -> Unit,
    val onSelect: (String) -> Unit,
    val onSelectAll: () -> Unit,
    val onClearSelection: () -> Unit,
    val onToggleSelected: () -> Unit,
    val onRemoveSelected: () -> Unit,
    val onRemove: (String) -> Unit,
    val onCheck: () -> Unit,
    val onUpdateAll: () -> Unit,
    val onUpdateSelected: () -> Unit,
    val onLock: (Collection<String>, Boolean) -> Unit,
    val onOnlyWarnings: (Boolean) -> Unit,
    val onOnlyUpdates: (Boolean) -> Unit,
    val onVersions: (String) -> Unit,
    val onCloseVersions: () -> Unit,
    val onChangeVersion: (ModMetadata) -> Unit,
    val onVerify: () -> Unit,
    val onCloseDeps: () -> Unit,
    val onInstallDeps: () -> Unit,
    val onHomepage: (String) -> Unit,
    val onExport: ((ModListFormat, Boolean) -> Unit)?,
    val onOpenFolder: () -> Unit = {},
    val onOpenConfigs: () -> Unit = {},
    val onResetMetadata: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModsScreen(state: ModsUiState, snackbar: SnackbarHostState, actions: ModsActions, handlers: ModsHandlers) {
    val instance = state.instance
    val hasLoader = instance != null && instance.loader != Loader.VANILLA
    var why by rememberSaveable { mutableStateOf<String?>(null) }
    var local by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val chosen = state.selectedMods()
    val single = chosen.singleOrNull()
    val anyLocked = chosen.any { it.lockKey in state.locked }
    val busy = state.busy
    val latestMods by rememberUpdatedState(state.mods)
    val latestActions by rememberUpdatedState(actions)
    val latestHandlers by rememberUpdatedState(handlers)
    // The parent builds new handlers on every state change; rows given new actions would all recompose with it.
    val rowActions = remember(busy) {
        ContentListActions(
            onToggle = { key, on -> latestHandlers.onToggle(key, on) },
            onOpen = { key ->
                val meta = latestMods.firstOrNull { it.fileName == key }?.metadata
                val id = meta?.projectId
                if (id != null && meta.source in latestActions.sources) latestActions.onOpenMod(id, meta.source) else local = key
            },
            onSelect = { latestHandlers.onSelect(it) },
            onWarning = { why = it },
            canToggle = !busy,
        )
    }
    ContentPage(
        bars = ContentPageBars(
            title = stringResource(R.string.content_mods),
            subtitle = instance?.name,
            onBack = actions.onBack,
            overflow = listOfNotNull(
                MenuEntry(stringResource(R.string.content_check_updates), Icons.Filled.Update, onClick = handlers.onCheck).takeIf { hasLoader && !busy },
                MenuEntry(stringResource(R.string.content_verify_deps), Icons.Filled.Rule, onClick = handlers.onVerify).takeIf { hasLoader && !busy },
                MenuEntry(stringResource(R.string.export_list), Icons.Filled.IosShare) { exporting = true }.takeIf { !state.isEmpty && handlers.onExport != null },
                MenuEntry(stringResource(R.string.pages_open_folder), Icons.Filled.FolderOpen, onClick = handlers.onOpenFolder).takeIf { instance != null },
                MenuEntry(stringResource(R.string.content_open_configs), Icons.Filled.Tune, onClick = handlers.onOpenConfigs).takeIf { hasLoader },
            ),
            selectionActions = {
                if (chosen.any { it.fileName in state.updates }) ToolbarIcon(Icons.Filled.SystemUpdateAlt, stringResource(R.string.content_update), handlers.onUpdateSelected, enabled = !busy)
                ToolbarIcon(Icons.Filled.ToggleOn, stringResource(R.string.content_enable_disable), handlers.onToggleSelected, enabled = !busy)
                ToolbarIcon(Icons.Filled.Delete, stringResource(R.string.content_remove), handlers.onRemoveSelected, enabled = !busy)
            },
            selectionOverflow = listOfNotNull(
                MenuEntry(stringResource(R.string.content_select_all), Icons.Filled.SelectAll, onClick = handlers.onSelectAll),
                if (anyLocked) MenuEntry(stringResource(R.string.content_unlock_updates), Icons.Filled.LockOpen) { handlers.onLock(state.selected, false) }
                else MenuEntry(stringResource(R.string.content_lock_updates), Icons.Filled.Lock) { handlers.onLock(state.selected, true) },
                single?.takeIf { it.metadata?.projectId != null && it.metadata?.source in actions.sources && !busy }?.let {
                    MenuEntry(stringResource(R.string.content_change_version), Icons.Filled.History) { handlers.onVersions(it.fileName) }
                },
                single?.homepage()?.let { url -> MenuEntry(stringResource(R.string.content_view_homepage), Icons.AutoMirrored.Filled.OpenInNew) { handlers.onHomepage(url) } },
                MenuEntry(stringResource(R.string.content_reset_metadata), Icons.Filled.RestartAlt, onClick = handlers.onResetMetadata)
                    .takeIf { !busy && chosen.any { it.metadata != null } },
            ),
            toolbar = if (state.isEmpty) null else {
                {
                    ToolbarIcon(Icons.Filled.FileOpen, stringResource(R.string.content_add_file), handlers.onAddFile, enabled = hasLoader)
                    ToolbarIcon(Icons.Filled.Update, stringResource(R.string.content_check_updates), handlers.onCheck, enabled = hasLoader && !busy)
                }
            },
            fab = if (hasLoader && !state.isEmpty) { { ToolbarFab(Icons.Filled.Download, stringResource(R.string.content_download_mods), actions.onDownload) } } else null,
        ),
        selected = state.selected.size,
        onClearSelection = handlers.onClearSelection,
        query = state.query,
        onQuery = handlers.onQuery,
        snackbar = snackbar,
        searchable = !state.isEmpty,
    ) { bottom ->
        val visible = state.visible
        val phase = when {
            state.loading -> ModsPhase.Loading
            instance == null -> ModsPhase.Missing
            !hasLoader && state.isEmpty -> ModsPhase.NoLoader
            state.isEmpty -> ModsPhase.Empty
            else -> ModsPhase.List
        }
        val swap = AppMotion.fadeThrough()
        AnimatedContent(phase, transitionSpec = { swap }, label = "modsPhase", modifier = Modifier.fillMaxSize()) { p ->
            when (p) {
                ModsPhase.Loading -> LoadingBox()
                ModsPhase.Missing -> EmptyState(
                    Icons.Filled.Warning,
                    stringResource(R.string.instance_missing_title),
                    stringResource(R.string.instance_missing_body),
                )
                ModsPhase.NoLoader -> EmptyState(
                    Icons.Filled.Warning,
                    stringResource(R.string.content_empty_noloader_title),
                    stringResource(R.string.content_empty_noloader_body),
                )
                ModsPhase.Empty -> EmptyState(
                    ContentKind.MODS.glyph(),
                    stringResource(R.string.content_empty_mods_title),
                    stringResource(R.string.content_empty_mods_body, loaderLine(instance!!.loader, instance.minecraftVersion)),
                    actionLabel = stringResource(R.string.content_download_mods),
                    onAction = actions.onDownload,
                    footer = { SecondaryButton(stringResource(R.string.content_add_file), handlers.onAddFile) },
                )
                ModsPhase.List -> LazyColumn(
                    contentPadding = contentPadding(bottom),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (busy || state.warnings > 0 || state.updateCount > 0) {
                        item(key = "filters", contentType = "filters") { FilterRow(state, handlers) }
                    }
                    if (visible.isEmpty()) {
                        item(key = "no-results") {
                            EmptyState(
                                Icons.Filled.SearchOff,
                                stringResource(R.string.content_no_results),
                                "",
                                modifier = Modifier.heightIn(min = 320.dp),
                                actionLabel = stringResource(R.string.content_clear_search),
                                onAction = { handlers.onQuery(""); handlers.onOnlyUpdates(false); handlers.onOnlyWarnings(false) },
                            )
                        }
                    }
                    contentRows(visible.map(state::item), ContentKind.MODS, state.selected, rowActions)
                }
            }
        }
    }
    why?.let { key ->
        val mod = state.mods.firstOrNull { it.fileName == key }
        if (mod == null) why = null else WhySheet(
            state.nameOf(mod),
            mod.verdict?.reasons.orEmpty().filter { it.level != Level.WORKS }.map { it.text() },
            onDismiss = { why = null },
        )
    }
    local?.let { key ->
        val mod = state.mods.firstOrNull { it.fileName == key }
        if (mod == null) local = null else LocalFileSheet(
            name = state.nameOf(mod),
            detail = listOfNotNull(mod.fileName, megabytesText(((mod.sizeBytes + 524_288) / 1_048_576).toInt().coerceAtLeast(1))).joinToString(" · "),
            onRemove = { handlers.onRemove(key) },
            onDismiss = { local = null },
        )
    }
    handlers.onExport?.takeIf { exporting }?.let { ExportListDialog(onExport = it, onDismiss = { exporting = false }) }
    state.versionPick?.let { VersionSheet(it, handlers.onCloseVersions, handlers.onChangeVersion) }
    state.missingDeps?.let { DepsSheet(it, handlers) }
}

@Composable
private fun loaderLine(loader: Loader, minecraft: String) = stringResource(R.string.content_loader_line, loaderName(loader), minecraft)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilterRow(state: ModsUiState, handlers: ModsHandlers) {
    Column(Modifier.fillMaxWidth().padding(bottom = Space.s)) {
        val working = state.working
        if (state.checking || working != null) {
            Text(
                if (working != null) stringResource(R.string.content_working, working) else stringResource(R.string.content_checking),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xs),
            )
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(vertical = Space.s))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            if (state.warnings > 0) {
                BrickChip(
                    label = pluralStringResource(R.plurals.content_may_not_work, state.warnings, state.warnings),
                    selected = state.onlyWarnings,
                    onClick = { handlers.onOnlyWarnings(!state.onlyWarnings) },
                    icon = Icons.Filled.Warning,
                    warning = true,
                )
            }
            if (state.updateCount > 0) {
                BrickChip(
                    label = pluralStringResource(R.plurals.content_updates, state.updateCount, state.updateCount),
                    selected = state.onlyUpdates,
                    onClick = { handlers.onOnlyUpdates(!state.onlyUpdates) },
                )
                SecondaryButton(stringResource(R.string.content_update_all), handlers.onUpdateAll, enabled = working == null && !state.checking)
            }
        }
    }
}

@Composable
private fun LocalFileSheet(name: String, detail: String, onRemove: () -> Unit, onDismiss: () -> Unit) {
    BrickSheet(onDismiss, title = name) {
        val hideAndRun = rememberHideAndRun()
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SecondaryButton(stringResource(R.string.content_remove), { hideAndRun(onRemove) }, Modifier.fillMaxWidth(), icon = Icons.Filled.Delete, destructive = true)
    }
}

private enum class ModsPhase { Loading, Missing, NoLoader, Empty, List }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun VersionSheet(pick: VersionPick, onClose: () -> Unit, onChange: (ModMetadata) -> Unit) {
    BrickSheet(onClose, title = stringResource(R.string.content_change_version), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hide = rememberHideSheet()
        val hideAndRun = rememberHideAndRun()
        Text(pick.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = Space.m))
        val versions = pick.versions
        when {
            pick.failed -> Text(stringResource(R.string.content_versions_failed), modifier = Modifier.padding(vertical = Space.s))
            versions == null -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { LoadingIndicator() }
            versions.isEmpty() -> Text(stringResource(R.string.content_versions_none), modifier = Modifier.padding(vertical = Space.s))
            else -> versions.forEachIndexed { i, v ->
                val current = v.versionId != null && v.versionId == pick.current
                SegmentedPickRow(
                    seg = Seg(i, versions.size),
                    selected = current,
                    headline = { Text(v.version ?: v.name, maxLines = 1) },
                    supporting = if (current) { { Text(stringResource(R.string.content_installed)) } } else null,
                    onClick = { if (current) hide() else hideAndRun { onChange(v) } },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DepsSheet(missing: List<RequiredMod>, handlers: ModsHandlers) {
    BrickSheet(handlers.onCloseDeps, title = stringResource(R.string.content_deps_title), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hideAndRun = rememberHideAndRun()
        Text(
            stringResource(R.string.content_deps_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Space.m),
        )
        missing.forEachIndexed { i, r ->
            SegmentedRow(
                seg = Seg(i, missing.size),
                headline = { Text(r.title, maxLines = 1) },
                supporting = { Text(if (r.turnOn != null) stringResource(R.string.content_deps_turn_on) else r.meta?.version.orEmpty(), maxLines = 1) },
            )
        }
        MainButton(stringResource(R.string.content_install), { hideAndRun(handlers.onInstallDeps) }, Modifier.fillMaxWidth().padding(top = Space.l))
    }
}
