package com.phonelauncher.app.ui.browse

import com.phonelauncher.app.ui.components.GamepadKeys
import com.phonelauncher.app.ui.components.PadKeyboardField
import com.phonelauncher.app.ui.components.searchFieldFocus
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import com.phonelauncher.app.ui.components.ToolbarIcon
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.ContentBatch
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.FloatingBarGap
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.ProjectIcon
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.VerdictBadge
import com.phonelauncher.app.ui.components.VerdictMark
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.text
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.app.ui.components.rememberTypedText
import com.phonelauncher.core.model.SearchFilter
import com.phonelauncher.core.model.SearchSort
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Spacer
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.IconToggle
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.components.rememberHideSheet
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.components.shortWindow
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces

class BrowseActions(
    val onBack: () -> Unit,
    val onOpen: (ModProject) -> Unit,
    val onQuery: (String) -> Unit = {},
    val onOnlyWorks: (Boolean) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onSource: (ModSource) -> Unit = {},
    val onSort: (SearchSort) -> Unit = {},
    val onToggleCategory: (String) -> Unit = {},
    val onClearCategories: () -> Unit = {},
    val onGameVersion: (String?) -> Unit = {},
    val onLoader: (Loader?) -> Unit = {},
    val onToggle: (BrowseItem) -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onReview: () -> Unit = {},
    val onCloseReview: () -> Unit = {},
    val onChooseVersion: (String, String) -> Unit = { _, _ -> },
    val onDataPackTarget: (DataPackTarget) -> Unit = {},
    val onDataPackTargetsOpen: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onDismissBatch: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
)

@Composable
fun BrowseRoute(vm: BrowseViewModel, onBack: () -> Unit, onOpen: (ModProject) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refreshInstalled() }
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refreshInstalled() else resumedBefore = true
        onPauseOrDispose {}
    }
    BrowseScreen(
        state,
        BrowseActions(
            onBack = onBack,
            onOpen = onOpen,
            onQuery = vm::setQuery,
            onOnlyWorks = vm::setOnlyWorks,
            onRetry = vm::retry,
            onSource = vm::setSource,
            onSort = vm::setSort,
            onToggleCategory = vm::toggleCategory,
            onClearCategories = vm::clearCategories,
            onGameVersion = vm::setGameVersion,
            onLoader = vm::setLoader,
            onToggle = vm::toggle,
            onClearSelection = vm::clearSelection,
            onReview = vm::openReview,
            onCloseReview = vm::closeReview,
            onChooseVersion = vm::chooseVersion,
            onDataPackTarget = vm::chooseDataPackTarget,
            onDataPackTargetsOpen = vm::refreshDataPackTargets,
            onDownload = vm::download,
            onDismissBatch = vm::dismissBatch,
            onLoadMore = vm::loadMore,
        ),
    )
}

@Composable
private fun browseTitle(state: BrowseUiState): String = when (state.type) {
    ProjectType.MOD -> stringResource(R.string.browse_title_mods)
    ProjectType.RESOURCEPACK -> stringResource(R.string.browse_title_resource_packs)
    ProjectType.SHADER -> stringResource(R.string.browse_title_shader_packs)
    ProjectType.DATAPACK -> stringResource(R.string.browse_title_data_packs)
    ProjectType.MODPACK -> sourceName(state.source)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BrowseScreen(state: BrowseUiState, actions: BrowseActions) {
    val snackbar = remember { SnackbarHostState() }
    BatchMessages(state.batch, state.type, snackbar, actions.onDismissBatch)
    BackHandler(enabled = state.selected.isNotEmpty()) { actions.onClearSelection() }
    val subtitle = state.instance?.let { i -> stringResource(R.string.browse_subtitle, loaderName(i.loader), i.minecraftVersion) }
    var toolbarHeight by remember { mutableStateOf(0.dp) }
    val showToolbar = state.selected.isNotEmpty() || state.batch?.finished == false
    val toolbarPad by AppMotion.animateNonNegativeDpAsState(
        if (showToolbar) toolbarHeight + FloatingBarGap else 0.dp,
        label = "browseToolbarPad",
    )
    PageScaffold(
        title = browseTitle(state),
        subtitle = subtitle,
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = toolbarPad + LocalLaunchCardHeight.current)) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize()) {
                BrowseSearchField(state.query, state.source, actions.onQuery)
                Filters(state, actions)
                Results(state, actions, toolbarPad = toolbarPad, modifier = Modifier.weight(1f))
            }
            AnimatedVisibility(
                visible = showToolbar,
                enter = AppMotion.riseIn(),
                exit = AppMotion.sinkOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                SelectionToolbar(
                    state,
                    actions,
                    Modifier.reportHeight(LocalDensity.current) { if (showToolbar) toolbarHeight = it },
                )
            }
        }
    }
    state.review?.let { ReviewSheet(state, it, actions) }
}

/** The search field stays where it is; focusing it only swaps the icon and widens the pill, so the list below never changes. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BrowseSearchField(query: String, source: ModSource, onQuery: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val typed = rememberTypedText(query)
    val inset by AppMotion.animateNonNegativeDpAsState(
        if (focused) Space.s else PageMargin,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "searchInset",
    )
    val topPad = if (shortWindow()) Space.xs else Space.s
    Surface(
        shape = SearchBarDefaults.inputFieldShape,
        color = LauncherSurfaces.segment,
        modifier = Modifier.fillMaxWidth().padding(start = inset, end = inset, top = topPad),
    ) {
        PadKeyboardField {
            SearchBarDefaults.InputField(
                query = typed.text,
                onQueryChange = { typed.type(it); onQuery(it) },
                onSearch = { if (GamepadKeys.padActive) focus.moveFocus(FocusDirection.Down) else focus.clearFocus() },
                expanded = focused,
                onExpandedChange = {},
                placeholder = {
                    Text(stringResource(R.string.browse_search_in, sourceName(source)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = {
                    if (focused) {
                        InlineIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), { focus.clearFocus() })
                    } else {
                        Icon(Icons.Filled.Search, null)
                    }
                },
                trailingIcon = {
                    if (typed.text.isNotEmpty()) InlineIcon(Icons.Filled.Clear, stringResource(R.string.browse_clear), { typed.type(""); onQuery("") })
                },
                modifier = Modifier.fillMaxWidth().then(searchFieldFocus()).onFocusChanged { focused = it.isFocused },
            )
        }
    }
}

/** A clean batch ends with a snackbar; one with failures stays on screen as a sheet until it's read. */
@Composable
private fun BatchMessages(batch: ContentBatch?, type: ProjectType, snackbar: SnackbarHostState, onDismiss: () -> Unit) {
    val finished = batch?.takeIf { it.finished } ?: return
    if (finished.failed.isNotEmpty()) {
        BatchResultSheet(finished, type, onDismiss)
        return
    }
    val message = if (finished.downloaded > 0) {
        pluralStringResource(R.plurals.browse_downloaded, finished.downloaded, finished.downloaded)
    } else {
        stringResource(R.string.browse_already_installed)
    }
    // Dismissing changes the key, so the snackbar runs in a scope that outlives this effect.
    val scope = rememberCoroutineScope()
    LaunchedEffect(finished) {
        scope.launch { snackbar.showSnackbar(message) }
        onDismiss()
    }
}

@Composable
private fun BatchResultSheet(batch: ContentBatch, type: ProjectType, onDismiss: () -> Unit) {
    BrickSheet(
        onDismiss,
        title = stringResource(R.string.browse_result_title, batch.total - batch.failed.size, batch.total),
        verticalArrangement = Arrangement.spacedBy(SegmentGap),
    ) {
        val hide = rememberHideSheet()
        Text(
            pluralStringResource(R.plurals.browse_result_body, batch.failed.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Space.s),
        )
        batch.failed.forEachIndexed { i, f ->
            SegmentedRow(
                seg = Seg(i, batch.failed.size),
                title = f.title,
                body = f.reason?.text() ?: when {
                    f.noSpace -> stringResource(R.string.pages_no_space)
                    f.busy == true && type == ProjectType.MOD -> stringResource(R.string.content_game_running)
                    f.busy == true -> stringResource(R.string.browse_game_running_packs)
                    f.busy == false -> stringResource(R.string.content_instance_busy)
                    else -> stringResource(R.string.browse_result_download_failed)
                },
                leading = if (f.reason != null) {
                    { VerdictBadge(Level.BROKEN, compact = true) }
                } else {
                    null
                },
            )
        }
        MainButton(stringResource(R.string.done), hide, Modifier.fillMaxWidth().padding(top = Space.l))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(state: BrowseUiState, actions: BrowseActions) {
    val compact = shortWindow()
    if (state.sources.size > 1 && !state.modpacks) {
        ConnectedChoice(
            options = state.sources.map { Choice(it, sourceName(it)) },
            selected = state.source,
            onSelect = actions.onSource,
            modifier = Modifier.padding(start = PageMargin, end = PageMargin, top = if (compact) Space.xs else Space.m),
        )
    }
    if (state.modpacks && state.filters.isEmpty()) return
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = if (compact) Space.xs else Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (SearchFilter.SORT in state.filters) {
            MenuChip(
                label = sortName(state.sort),
                active = state.sort != SearchSort.RELEVANCE,
                entries = SearchSort.entries.map { s -> MenuEntryData(sortName(s), s == state.sort) { actions.onSort(s) } },
            )
        }
        if (SearchFilter.CATEGORIES in state.filters) CategoriesChip(state, actions)
        if (state.modpacks) {
            if (SearchFilter.GAME_VERSION in state.filters) {
                MenuChip(
                    label = state.gameVersion ?: stringResource(R.string.browse_minecraft_version),
                    active = state.gameVersion != null,
                    entries = listOf(MenuEntryData(stringResource(R.string.browse_any), state.gameVersion == null) { actions.onGameVersion(null) }) +
                        state.gameVersions.map { v -> MenuEntryData(v, v == state.gameVersion) { actions.onGameVersion(v) } },
                )
            }
            if (SearchFilter.LOADER in state.filters) {
                MenuChip(
                    label = state.loader?.let { loaderName(it) } ?: stringResource(R.string.browse_mod_loader),
                    active = state.loader != null,
                    entries = listOf(MenuEntryData(stringResource(R.string.browse_any), state.loader == null) { actions.onLoader(null) }) +
                        Loader.entries.filter { it != Loader.VANILLA }.map { l -> MenuEntryData(loaderName(l), l == state.loader) { actions.onLoader(l) } },
                )
            }
        } else {
            BrickChip(stringResource(R.string.browse_hide_incompatible), state.onlyWorks, { actions.onOnlyWorks(!state.onlyWorks) })
        }
    }
}

private class MenuEntryData(val text: String, val selected: Boolean, val onClick: () -> Unit)

@Composable
private fun MenuChip(label: String, active: Boolean, entries: List<MenuEntryData>) {
    var open by remember { mutableStateOf(false) }
    Box {
        BrickChip(label, active, { open = true }, trailingIcon = Icons.Filled.ArrowDropDown)
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = entries.map { e -> MenuEntry(e.text, selected = e.selected) { open = false; e.onClick() } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoriesChip(state: BrowseUiState, actions: BrowseActions) {
    if (state.categories.isEmpty() && !state.categoriesLoading) return
    var open by rememberSaveable { mutableStateOf(false) }
    val count = state.chosenCategories.size
    BrickChip(
        if (count == 0) stringResource(R.string.browse_categories) else pluralStringResource(R.plurals.browse_categories_chosen, count, count),
        count > 0,
        { open = true },
        enabled = state.categories.isNotEmpty(),
        trailingIcon = Icons.Filled.ArrowDropDown,
    )
    if (open) {
        BrickSheet({ open = false }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.browse_categories), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (count > 0) SecondaryButton(stringResource(R.string.browse_categories_clear), actions.onClearCategories)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                state.categories.forEach { c ->
                    BrickChip(c.name, c.id in state.chosenCategories, { actions.onToggleCategory(c.id) })
                }
            }
        }
    }
}

@Composable
private fun sortName(sort: SearchSort): String = when (sort) {
    SearchSort.RELEVANCE -> stringResource(R.string.browse_sort_relevance)
    SearchSort.DOWNLOADS -> stringResource(R.string.browse_sort_downloads)
    SearchSort.FOLLOWS -> stringResource(R.string.browse_sort_follows)
    SearchSort.NEWEST -> stringResource(R.string.browse_sort_newest)
    SearchSort.UPDATED -> stringResource(R.string.browse_sort_updated)
}

@Composable
internal fun sourceName(source: ModSource): String = when (source) {
    ModSource.MODRINTH -> stringResource(R.string.source_modrinth)
    ModSource.ATLAUNCHER -> stringResource(R.string.source_atlauncher)
    ModSource.TECHNIC -> stringResource(R.string.source_technic)
    ModSource.LOCAL -> stringResource(R.string.source_modrinth)
    ModSource.BROWSER -> stringResource(R.string.browser_dl_from_browser)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Results(state: BrowseUiState, actions: BrowseActions, modifier: Modifier = Modifier, toolbarPad: androidx.compose.ui.unit.Dp = 0.dp) {
    val listState = rememberLazyListState()
    // Showing hidden rows inserts them above the first visible one, which the list would otherwise keep in place.
    // Only a real change scrolls: the effect also runs on every return to this screen.
    var listedOnlyWorks by rememberSaveable { mutableStateOf(state.onlyWorks) }
    LaunchedEffect(state.onlyWorks) {
        if (state.onlyWorks != listedOnlyWorks) {
            listedOnlyWorks = state.onlyWorks
            listState.scrollToItem(0)
        }
    }
    // Rows are keyed by project, so a new search would keep an old result in view; it starts at the top once its results land.
    val search = "${state.source}|${state.query}|${state.sort}|${state.chosenCategories.sorted()}|${state.gameVersion}|${state.loader}"
    var listedSearch by rememberSaveable { mutableStateOf(search) }
    LaunchedEffect(state.all) {
        if (search != listedSearch) {
            listedSearch = search
            listState.scrollToItem(0)
        }
    }
    if (state.canLoadMore && !state.moreFailed) {
        // Keyed on the count too, so a page that still fits on screen asks for the next one.
        LaunchedEffect(listState, state.all.size) {
            snapshotFlow { listState.layoutInfo.let { it.totalItemsCount > 0 && (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - LOAD_MORE_AHEAD } }
                .collect { nearEnd -> if (nearEnd) actions.onLoadMore() }
        }
    }
    Box(modifier.fillMaxWidth()) {
        val phase = when {
            state.loading && state.all.isEmpty() -> BrowsePhase.Loading
            state.error -> BrowsePhase.Error
            state.all.isEmpty() -> BrowsePhase.Empty
            state.visible.isEmpty() -> BrowsePhase.FilteredEmpty
            else -> BrowsePhase.List
        }
        val swap = AppMotion.fadeThrough()
        AnimatedContent(phase, transitionSpec = { swap }, label = "browseResults", modifier = Modifier.fillMaxSize()) { p ->
            when (p) {
                BrowsePhase.Loading -> LoadingBox()
                BrowsePhase.Error -> ErrorState(
                    state.busyMinutes?.let { pluralStringResource(R.plurals.browse_site_busy, it, it) } ?: stringResource(R.string.browse_error),
                    actions.onRetry,
                )
                BrowsePhase.Empty -> EmptyState(Icons.Filled.SearchOff, stringResource(R.string.browse_none_found), stringResource(R.string.browse_none_body))
                BrowsePhase.FilteredEmpty -> EmptyState(
                    Icons.Filled.SearchOff,
                    stringResource(R.string.browse_none_incompatible_title),
                    stringResource(R.string.browse_none_incompatible_body),
                    actionLabel = stringResource(R.string.browse_show_incompatible),
                    onAction = { actions.onOnlyWorks(false) },
                )
                BrowsePhase.List -> LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = Space.xl + toolbarPad + LocalLaunchCardHeight.current),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (state.type == ProjectType.DATAPACK) {
                        item(key = "datapacks-hint") {
                            Text(
                                stringResource(R.string.browse_datapacks_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs),
                            )
                        }
                    }
                    val count = state.visible.size
                    itemsIndexed(state.visible, key = { _, it -> it.project.projectId }) { i, item ->
                        ProjectRow(
                            item = item,
                            type = state.type,
                            selectable = state.instance != null,
                            selected = state.isSelected(item.project.projectId),
                            seg = Seg(i, count),
                            onClick = { actions.onOpen(item.project) },
                            onToggle = { actions.onToggle(item) },
                            modifier = with(AppMotion) { itemPlacement() },
                        )
                    }
                    if (state.loadingMore) {
                        item(key = "loading-more") {
                            Box(Modifier.fillMaxWidth().padding(Space.s), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(Scale.RowIcon)) }
                        }
                    } else if (state.moreFailed) {
                        item(key = "more-failed") {
                            SegmentedRow(
                                seg = Seg.Single,
                                title = stringResource(R.string.browse_error),
                                trailing = { RowButton(stringResource(R.string.try_again), actions.onLoadMore) },
                            )
                        }
                    }
                }
            }
        }
        if (state.loading && state.all.isNotEmpty()) {
            LoadingIndicator(Modifier.align(Alignment.TopCenter).padding(top = Space.s).size(Scale.RowIcon))
        }
    }
}

private enum class BrowsePhase { Loading, Error, Empty, FilteredEmpty, List }

/** How many rows before the end the next page starts loading. */
private const val LOAD_MORE_AHEAD = 5

private fun typeIcon(type: ProjectType): ImageVector = when (type) {
    ProjectType.MOD -> Icons.Filled.Extension
    ProjectType.RESOURCEPACK -> Icons.Filled.Palette
    ProjectType.SHADER -> Icons.Filled.WbSunny
    ProjectType.DATAPACK -> Icons.Filled.DataObject
    ProjectType.MODPACK -> Icons.Filled.Inventory2
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProjectRow(
    item: BrowseItem,
    type: ProjectType,
    selectable: Boolean,
    selected: Boolean,
    seg: Seg,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = item.project
    val c = MaterialTheme.colorScheme
    val accent = LauncherColors.accentText
    SegmentedRow(
        seg = seg,
        onClick = onClick,
        modifier = modifier,
        leading = { ProjectIcon(p.iconUrl, typeIcon(type)) },
        trailing = when {
            item.installed -> {
                {
                    Box(Modifier.size(Scale.RowIcon), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = stringResource(R.string.browse_installed),
                            tint = accent,
                        )
                    }
                }
            }
            selectable -> {
                {
                    val label = stringResource(if (selected) R.string.browse_deselect else R.string.browse_select, p.title)
                    IconToggle(
                        Icons.Filled.Add,
                        label,
                        checked = selected,
                        onCheckedChange = { onToggle() },
                        place = IconPlace.Segment,
                        checkedIcon = Icons.Filled.Check,
                    )
                }
            }
            else -> null
        },
        headline = {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(p.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
                if (!item.installed) {
                    // Centers the mark on the title's capital height, so it sits on the text line.
                    val capCenter = with(LocalDensity.current) { 6.dp.roundToPx() }
                    VerdictMark(item.verdict.level, Modifier.alignBy { it.measuredHeight / 2 + capCenter })
                }
            }
        },
        supporting = {
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                Text(
                    listOfNotNull(
                        p.author,
                        if (p.downloads > 0) stringResource(R.string.browse_downloads, compactCount(p.downloads)) else null,
                        if (item.installed) stringResource(R.string.browse_installed) else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (item.installed) accent else c.onSurfaceVariant,
                )
                Text(p.description, style = MaterialTheme.typography.bodyMedium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SelectionToolbar(state: BrowseUiState, actions: BrowseActions, modifier: Modifier = Modifier) {
    val activeBatch = state.batch?.takeIf { !it.finished }
    var lastBatch by remember { mutableStateOf(activeBatch) }
    var showingBatch by remember { mutableStateOf(activeBatch != null) }
    var lastCount by remember { mutableStateOf(state.selected.size) }
    if (activeBatch != null) {
        lastBatch = activeBatch
        showingBatch = true
    } else if (state.selected.isNotEmpty()) {
        showingBatch = false
    }
    if (state.selected.isNotEmpty()) lastCount = state.selected.size
    val displayBatch = if (showingBatch) activeBatch ?: lastBatch else null
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        modifier = modifier.padding(bottom = FloatingBarGap + LocalLaunchCardHeight.current),
    ) {
        if (displayBatch != null) {
            val total = displayBatch.total.coerceAtLeast(1)
            val currentIndex = (displayBatch.done + 1).coerceAtMost(total)
            LoadingIndicator(Modifier.align(Alignment.CenterVertically).size(Scale.Logo))
            Text(
                stringResource(R.string.browse_downloading, currentIndex, total, displayBatch.current.orEmpty()),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterVertically).padding(horizontal = Space.m).widthIn(max = 260.dp),
            )
        } else {
            ToolbarIcon(Icons.Filled.Close, stringResource(R.string.browse_clear_selection), actions.onClearSelection)
            Text(
                pluralStringResource(R.plurals.browse_selected, lastCount, lastCount),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).align(Alignment.CenterVertically).padding(end = Space.m),
            )
            MainButton(stringResource(R.string.browse_review), actions.onReview)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ReviewSheet(state: BrowseUiState, review: Review, actions: BrowseActions) {
    BrickSheet(actions.onCloseReview, title = stringResource(R.string.browse_review), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hideAndRun = rememberHideAndRun()
        when {
            review.failed -> Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(vertical = Space.s)) {
                Text(stringResource(R.string.browse_review_failed), style = MaterialTheme.typography.bodyLarge)
                SecondaryButton(stringResource(R.string.try_again), actions.onReview)
            }
            review.entries.isEmpty() -> Box(Modifier.fillMaxWidth().padding(Space.xxl), contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(Scale.Button))
            }
            else -> {
                review.entries.forEachIndexed { i, e -> ReviewRow(e, state.type, Seg(i, review.entries.size), actions) }
                if (review.dependencies.isNotEmpty()) {
                    GroupHeader(stringResource(R.string.browse_dependencies))
                    review.dependencies.forEachIndexed { i, d ->
                        SegmentedRow(
                            seg = Seg(i, review.dependencies.size),
                            title = d.title,
                            body = d.meta?.let { m -> versionLine(m) } ?: stringResource(R.string.browse_dep_enable),
                            leading = { ProjectIcon(d.meta?.iconUrl, Icons.Filled.Extension) },
                        )
                    }
                }
                state.dataPackTargets?.let { DataPackTargetRow(it, state.dataPackTarget, actions.onDataPackTarget, onOpen = actions.onDataPackTargetsOpen) }
                if (review.noShaderLoader) {
                    Text(
                        stringResource(R.string.browse_no_shader_loader),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = Space.s),
                    )
                }
                if (review.loading) {
                    Box(Modifier.fillMaxWidth().padding(Space.s), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(Scale.RowIcon)) }
                }
            }
        }
        MainButton(
            stringResource(R.string.browse_download),
            { hideAndRun(actions.onDownload) },
            Modifier.fillMaxWidth().padding(top = Space.l),
            enabled = !review.loading && review.downloads.isNotEmpty() && state.batch?.finished != false &&
                (state.type != ProjectType.DATAPACK || state.dataPackTarget != null),
        )
    }
}

@Composable
private fun ReviewRow(entry: ReviewEntry, type: ProjectType, seg: Seg, actions: BrowseActions) {
    var open by remember { mutableStateOf(false) }
    val chosen = entry.chosen
    val many = entry.versions.size > 1
    Box {
        SegmentedRow(
            seg = seg,
            headline = { Text(entry.project.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supporting = {
                Text(
                    chosen?.let { versionLine(it) } ?: stringResource(R.string.browse_review_no_version),
                    color = if (chosen == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leading = { ProjectIcon(entry.project.iconUrl, typeIcon(type)) },
            trailing = if (many) {
                { Icon(Icons.Filled.UnfoldMore, null) }
            } else {
                null
            },
            onClick = if (many) {
                { open = true }
            } else {
                null
            },
        )
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = entry.versions.take(MAX_VERSIONS).map { v ->
                MenuEntry(v.version ?: v.name, selected = v.versionId == chosen?.versionId) {
                    open = false
                    v.versionId?.let { actions.onChooseVersion(entry.project.projectId, it) }
                }
            },
        )
    }
}

/** The version, and that it has to come from a browser when its author blocks other downloads. */
@Composable
private fun versionLine(meta: ModMetadata): String {
    val version = meta.version ?: meta.name
    return if (meta.downloadUrl == null) "$version · ${stringResource(R.string.modpack_browser_only)}" else version
}

private const val MAX_VERSIONS = 30

fun compactCount(n: Long): String = when {
    n >= 1_000_000 -> "%.0fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.0fK".format(n / 1_000.0)
    else -> n.toString()
}
