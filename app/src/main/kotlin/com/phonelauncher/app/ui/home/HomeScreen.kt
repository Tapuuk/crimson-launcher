package com.phonelauncher.app.ui.home

import com.phonelauncher.app.ui.text.playedText
import com.phonelauncher.app.ui.instance.LaunchAs
import com.phonelauncher.app.ui.instance.LaunchAsPlayButton
import com.phonelauncher.app.ui.components.ToolbarWithPlay
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.key
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarExitDirection
import androidx.compose.material3.FloatingToolbarScrollBehavior
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.app.ui.browse.sourceName
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.BadgedIconAction
import com.phonelauncher.app.ui.controller.PadDevices
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.FloatingBarGap
import com.phonelauncher.app.ui.components.LauncherTopBar
import com.phonelauncher.app.ui.components.launcherTopBarScroll
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.icons.IconHooks
import com.phonelauncher.app.ui.icons.IconPickerSheet
import com.phonelauncher.app.ui.icons.InstanceIconView
import com.phonelauncher.app.ui.instance.InstanceMenu
import com.phonelauncher.app.ui.instance.InstanceMenuActions
import com.phonelauncher.app.ui.instance.InstanceOpsHooks
import com.phonelauncher.app.ui.instance.InstanceOpsViewModel
import com.phonelauncher.app.ui.instance.LocalInstanceOps
import com.phonelauncher.app.ui.instance.rememberInstanceOps
import com.phonelauncher.app.instance.PendingDelete
import kotlinx.coroutines.flow.MutableStateFlow
import com.phonelauncher.app.ui.instance.instanceCustomActions
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.motion.rememberHaptics
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import com.phonelauncher.app.ui.components.focusRing

class HomeActions(
    val onOpenInstance: (String) -> Unit,
    val onCreate: () -> Unit,
    val onImport: () -> Unit,
    val onSettings: () -> Unit,
    val onSignIn: () -> Unit,
    val onManageAccounts: () -> Unit = {},
    /** Sites whose modpacks the Add menu offers, like the pages of Prism's Add Instance. */
    val packSources: List<ModSource> = emptyList(),
    val onBrowseModpacks: (ModSource) -> Unit = {},
    val onController: () -> Unit = {},
)

@Composable
fun HomeRoute(
    vm: HomeViewModel,
    actions: HomeActions,
    detailPane: @Composable (String) -> Unit,
    opsVm: InstanceOpsViewModel? = null,
    launchAs: LaunchAs? = null,
    onPlayAs: ((String, com.phonelauncher.core.model.Account) -> Unit)? = null,
    banner: @Composable () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val savedIcons by vm.savedIcons.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val iconFailed = stringResource(R.string.icon_image_failed)
    LaunchedEffect(Unit) { vm.refresh() }
    LaunchedEffect(vm) { vm.iconFailed.collect { snackbar.showSnackbar(iconFailed) } }
    val ops = opsVm?.let { rememberInstanceOps(it) }
    val pending by remember(opsVm) { opsVm?.pending ?: MutableStateFlow(emptyList()) }.collectAsStateWithLifecycle()
    ops?.let { LaunchedEffect(it) { it.messages.collect { msg -> snackbar.showSnackbar(msg) } } }
    if (opsVm != null) DeleteSnackbar(pending, opsVm, snackbar)
    val hidden = remember(pending) { pending.mapTo(HashSet()) { it.id } }
    val shown = remember(state, hidden) { state.without(hidden) }
    val effectiveLaunchAs = if (launchAs != null && onPlayAs != null) {
        LaunchAs(launchAs.state) { account -> shown.selectedId?.let { onPlayAs(it, account) } }
    } else {
        launchAs
    }
    CompositionLocalProvider(LocalInstanceOps provides ops) {
        HomeScreen(
            shown,
            actions,
            onSelect = vm::select,
            onPlay = { shown.selectedId?.let(vm::launch) },
            detailPane = detailPane,
            onRetry = vm::refresh,
            onLaunch = vm::launch,
            icons = IconHooks(
                onPick = vm::setIcon,
                onImage = vm::setIconImage,
                onFrame = vm::setIconFrame,
                onDeleteSaved = vm::deleteSavedIcon,
                onRefreshSaved = vm::refreshSavedIcons,
                savedIcons = savedIcons,
                legacyKey = vm::savedIconKeyForLegacy,
            ),
            snackbar = snackbar,
            ops = ops,
            launchAs = effectiveLaunchAs,
            onPickAccount = vm::setAccount,
            filters = remember(vm) { HomeFilterActions(vm::setQuery, vm::setSort, vm::setGroupFilter, vm::toggleGroup, vm::setGroup) },
            banner = banner,
        )
    }
}

/** "Deleted %s · Undo" for the newest delete; older ones are committed once a newer one takes the Snackbar. */
@Composable
private fun DeleteSnackbar(pending: List<PendingDelete>, vm: InstanceOpsViewModel, snackbar: SnackbarHostState) {
    val newest = pending.lastOrNull() ?: return
    val message = stringResource(R.string.instance_deleted, newest.name)
    val undo = stringResource(R.string.undo)
    LaunchedEffect(newest.id) {
        pending.dropLast(1).forEach { vm.commitDelete(it.id) }
        val result = snackbar.showSnackbar(message, actionLabel = undo, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.undoDelete(newest.id) else vm.commitDelete(newest.id)
    }
}

internal fun HomeUiState.without(hidden: Set<String>): HomeUiState {
    if (hidden.isEmpty()) return this
    val left = cards.filterNot { it.instance.id in hidden }
    val id = selectedId?.takeIf { it !in hidden } ?: left.firstOrNull()?.instance?.id
    val card = if (id == selectedId) selected else left.firstOrNull { it.instance.id == id }
    val sections = this.sections.map { it.copy(cards = it.cards.filterNot { c -> c.instance.id in hidden }) }.filter { it.cards.isNotEmpty() }
    val gone = cards.size - left.size
    return copy(cards = left, sections = sections, total = (total - gone).coerceAtLeast(0), selectedId = id, selected = card, selectedPlayedMs = card?.instance?.playTimeMs ?: 0)
}

/** Prism's main window for a phone: a grid of instance tiles, and a launch bar with the selected one and Play. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    actions: HomeActions,
    onSelect: (String) -> Unit,
    onPlay: () -> Unit,
    detailPane: @Composable (String) -> Unit = {},
    onRetry: () -> Unit = {},
    onLaunch: (String) -> Unit = {},
    icons: IconHooks? = null,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    ops: InstanceOpsHooks? = null,
    launchAs: LaunchAs? = null,
    onPickAccount: (String) -> Unit = {},
    filters: HomeFilterActions = HomeFilterActions(),
    /** Shown above the games, such as the update card. */
    banner: @Composable () -> Unit = {},
) {
    var iconFor by rememberSaveable { mutableStateOf<String?>(null) }
    var groupFor by rememberSaveable { mutableStateOf<String?>(null) }
    val open = remember(onSelect, actions) {
        { id: String ->
            onSelect(id)
            actions.onOpenInstance(id)
        }
    }
    val menu = remember(onLaunch, open, icons, filters.onSetGroup, ops) {
        InstanceMenuActions(
            onPlay = onLaunch,
            onEdit = open,
            onChangeIcon = if (icons != null) { id -> iconFor = id } else null,
            onChangeGroup = if (filters.onSetGroup != null) { id -> groupFor = id } else null,
            ops = ops,
        )
    }
    val scroll = launcherTopBarScroll()
    val toolbarScroll = FloatingToolbarDefaults.exitAlwaysScrollBehavior(exitDirection = FloatingToolbarExitDirection.Bottom)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = maxWidth >= 840.dp && maxHeight >= 480.dp
        val safeHorizontal = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
        Row(Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier
                    .then(if (twoPane) Modifier.width(420.dp) else Modifier.fillMaxWidth())
                    .fillMaxHeight()
                    .windowInsetsPadding(if (twoPane) WindowInsets.safeDrawing.only(WindowInsetsSides.Start) else safeHorizontal)
                    .nestedScroll(scroll.nestedScrollConnection)
                    .nestedScroll(toolbarScroll),
                containerColor = LauncherSurfaces.page,
                contentWindowInsets = WindowInsets(0),
                snackbarHost = { SnackbarHost(snackbar, Modifier.navigationBarsPadding()) },
                topBar = {
                    LauncherTopBar(
                        title = stringResource(R.string.home_title),
                        scroll = scroll,
                        brand = true,
                        actions = {
                            AddInstanceButton(actions)
                            ControllerButton(actions.onController)
                            IconAction(Icons.Filled.Settings, stringResource(R.string.settings_title), actions.onSettings)
                            AccountButton(state, actions, onPickAccount)
                        },
                    )
                },
            ) { padding ->
                val density = LocalDensity.current
                var barHeight by remember { mutableStateOf(0.dp) }
                val launchCard = LocalLaunchCardHeight.current
                val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val showBar = !twoPane && state.selected != null && launchCard == 0.dp
                val barSpace by AppMotion.animateNonNegativeDpAsState(
                    if (showBar) barHeight + FloatingBarGap else 0.dp,
                    label = "barSpace",
                )
                BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                    val bodyKind = when {
                        state.loading -> 0
                        state.error -> 1
                        state.total == 0 -> 2
                        else -> 3
                    }
                    val bodySwap = AppMotion.fadeThrough()
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.padding(horizontal = PageMargin)) { banner() }
                        Box(Modifier.weight(1f)) {
                            AnimatedContent(targetState = bodyKind, transitionSpec = { bodySwap }, label = "homeBody") { kind ->
                                when (kind) {
                                    0 -> LoadingBox()
                                    1 -> EmptyState(
                                        icon = Icons.Filled.Warning,
                                        title = stringResource(R.string.error_title),
                                        body = stringResource(R.string.home_load_failed),
                                        actionLabel = stringResource(R.string.try_again),
                                        onAction = onRetry,
                                    )
                                    2 -> EmptyState(
                                        icon = Icons.Filled.SportsEsports,
                                        title = stringResource(R.string.home_empty_title),
                                        body = stringResource(R.string.home_empty_body),
                                        actionLabel = stringResource(R.string.home_new),
                                        onAction = actions.onCreate,
                                    )
                                    else -> {
                                        val motion = MaterialTheme.motionScheme
                                        LazyVerticalGrid(
                                            columns = GridCells.Adaptive(TileMinWidth * density.fontScale.coerceIn(1f, 2f)),
                                            contentPadding = PaddingValues(
                                                start = PageMargin,
                                                end = PageMargin,
                                                top = Space.s,
                                                bottom = navBottom + launchCard + barSpace + FloatingBarGap * 2,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                                            verticalArrangement = Arrangement.spacedBy(Space.s),
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            if (state.showSearch) {
                                                item(key = "search", span = { GridItemSpan(maxLineSpan) }, contentType = "search") {
                                                    HomeSearchField(state.query, filters.onQuery)
                                                }
                                            }
                                            if (state.total > 1) {
                                                item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
                                                    HomeFilterRow(state.sort, state.groups, state.hasUngrouped, state.group, filters)
                                                }
                                            }
                                            if (state.cards.isEmpty()) {
                                                item(key = "no-match", span = { GridItemSpan(maxLineSpan) }, contentType = "no-match") {
                                                    Text(
                                                        stringResource(R.string.home_no_match),
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(vertical = Space.xl),
                                                    )
                                                }
                                            }
                                            val tiles = { cards: List<InstanceCard> ->
                                                items(cards, key = { it.instance.id }, contentType = { "instance" }) { card ->
                                                    val id = card.instance.id
                                                    val selected = id == state.selectedId
                                                    InstanceTile(
                                                        instance = card.instance,
                                                        installing = id in state.installing,
                                                        selected = selected,
                                                        onClick = { if (selected) open(id) else onSelect(id) },
                                                        menu = menu,
                                                        modifier = Modifier.animateItem(
                                                            motion.defaultEffectsSpec(),
                                                            motion.defaultSpatialSpec(),
                                                            motion.defaultEffectsSpec(),
                                                        ),
                                                    )
                                                }
                                            }
                                            if (state.sections.isEmpty()) tiles(state.cards)
                                            state.sections.forEach { section ->
                                                item(key = "group:${section.key}", span = { GridItemSpan(maxLineSpan) }, contentType = "group") {
                                                    HomeGroupHeader(
                                                        name = section.key.ifEmpty { stringResource(R.string.home_group_none) },
                                                        count = section.cards.size,
                                                        collapsed = section.collapsed,
                                                        onToggle = { filters.onToggleGroup(section.key) },
                                                        modifier = Modifier.animateItem(
                                                            motion.defaultEffectsSpec(),
                                                            motion.defaultSpatialSpec(),
                                                            motion.defaultEffectsSpec(),
                                                        ),
                                                    )
                                                }
                                                if (!section.collapsed) tiles(section.cards)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val selected = state.selected
                    var lastSelected by remember { mutableStateOf(selected) }
                    if (selected != null) lastSelected = selected
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showBar && selected != null,
                        enter = AppMotion.riseIn(),
                        exit = AppMotion.sinkOut(),
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        (selected ?: lastSelected)?.let { shown ->
                            LaunchBar(
                                state = state,
                                instance = shown.instance,
                                onOpen = open,
                                onPlay = onPlay,
                                menu = menu,
                                launchAs = launchAs,
                                scrollBehavior = toolbarScroll,
                                maxWidth = maxWidth - PageMargin * 2,
                                modifier = Modifier
                                    .navigationBarsPadding()
                                    .padding(bottom = launchCard + FloatingBarGap)
                                    .reportHeight(density) { barHeight = it },
                            )
                        }
                    }
                }
            }
            if (twoPane) {
                Box(Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(safeHorizontal)) {
                    val id = state.selectedId
                    if (id != null) key(id) { detailPane(id) }
                    else EmptyState(Icons.Filled.Tune, stringResource(R.string.home_pick_title), stringResource(R.string.home_pick_body))
                }
            }
        }
    }
    val iconInstance = state.cards.firstOrNull { it.instance.id == iconFor }?.instance
    if (iconInstance != null && icons != null) IconPickerSheet(iconInstance, icons, onDismiss = { iconFor = null })
    val groupInstance = state.cards.firstOrNull { it.instance.id == groupFor }?.instance
    val setGroup = filters.onSetGroup
    if (groupInstance != null && setGroup != null) {
        ChangeGroupDialog(
            current = groupInstance.settings.group,
            groups = state.groups,
            onPick = {
                setGroup(groupInstance.id, it)
                groupFor = null
            },
            onDismiss = { groupFor = null },
        )
    }
}

private val TileMinWidth = 160.dp

/** Prism's Add Instance sources. Modrinth joins when its browse screen exists. */
@Composable
private fun AddInstanceButton(actions: HomeActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        IconAction(Icons.Filled.Add, stringResource(R.string.home_new), { open = true })
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = listOf(
                MenuEntry(stringResource(R.string.home_add_custom), Icons.Filled.AddCircle) { open = false; actions.onCreate() },
                MenuEntry(stringResource(R.string.home_add_import), Icons.Filled.FolderZip) { open = false; actions.onImport() },
            ) + actions.packSources.map { source ->
                val name = sourceName(source)
                MenuEntry(name, Icons.Filled.Inventory2) { open = false; actions.onBrowseModpacks(source) }
            },
        )
    }
}

/** Minecraft version and loader, the only line under a tile's name. */
@Composable
private fun versionLine(i: Instance): String =
    if (i.loader == Loader.VANILLA && i.name.trim() == i.minecraftVersion) loaderName(i.loader) else "${i.minecraftVersion} · ${loaderName(i.loader)}"

/** One instance: icon, name and version. Tap selects it, tapping the selected one opens it, long press opens its menu. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InstanceTile(instance: Instance, installing: Boolean, selected: Boolean, onClick: () -> Unit, menu: InstanceMenuActions, modifier: Modifier = Modifier) {
    val motion = MaterialTheme.motionScheme
    val haptics = rememberHaptics()
    val corner by AppMotion.animateNonNegativeDpAsState(
        if (selected) 32.dp else 28.dp,
        animationSpec = motion.defaultSpatialSpec(),
        label = "tileCorner",
    )
    val container by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else LauncherSurfaces.segment,
        motion.defaultEffectsSpec(),
        label = "tileColor",
    )
    val content = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val shape = remember(corner) { RoundedCornerShape(corner) }
    var menuOpen by remember { mutableStateOf(false) }
    val a11yActions = instanceCustomActions(instance.id, menu)
    Surface(
        color = container,
        contentColor = content,
        shape = shape,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .focusRing(shape)
            .combinedClickable(
                onClick = {
                    haptics.tick()
                    onClick()
                },
                onClickLabel = if (selected) stringResource(R.string.home_open_instance, instance.name) else stringResource(R.string.home_select),
                onLongClick = {
                    haptics.longPress()
                    menuOpen = true
                },
                onLongClickLabel = stringResource(R.string.home_card_menu),
            )
            .semantics {
                this.selected = selected
                customActions = a11yActions
            },
    ) {
        Box {
            Box(Modifier.align(Alignment.BottomStart)) { InstanceMenu(instance.id, menu, menuOpen) { menuOpen = false } }
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                InstanceIconView(instance, size = 56.dp)
                Spacer(Modifier.size(SegmentGap))
                Text(
                    instance.name,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        installing -> stringResource(R.string.home_tile_installing, versionLine(instance))
                        !instance.installed -> stringResource(R.string.home_tile_not_installed, versionLine(instance))
                        else -> versionLine(instance)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (!instance.installed || installing) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AnimatedContent(
                targetState = selected,
                transitionSpec = { scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                label = "tileCheck",
                modifier = Modifier.align(Alignment.TopEnd).padding(Space.m),
            ) { s ->
                if (s) Icon(Icons.Filled.CheckCircle, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                else Spacer(Modifier.size(24.dp))
            }
        }
    }
}

/** When the name would get less than this many sp beside the icon and menu, the bar keeps only the name (big fonts, largest display size). */
private const val LaunchBarMinNameSp = 54

/** The floating launch bar: the selected instance (tap opens it), its menu, and Play. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LaunchBar(
    state: HomeUiState,
    instance: Instance,
    onOpen: (String) -> Unit,
    onPlay: () -> Unit,
    menu: InstanceMenuActions,
    launchAs: LaunchAs?,
    scrollBehavior: FloatingToolbarScrollBehavior,
    maxWidth: Dp,
    modifier: Modifier,
) {
    val busy = state.launch is LaunchState.Working || state.launch is LaunchState.NoPicture || state.launch is LaunchState.Hung
    var menuOpen by remember { mutableStateOf(false) }
    var playWidth by remember { mutableIntStateOf(0) }
    ToolbarWithPlay(
        scrollBehavior = scrollBehavior,
        play = {
            LaunchAsPlayButton(
                label = stringResource(R.string.play_named, instance.name),
                onPlay = onPlay,
                launchAs = launchAs,
                instance = instance,
                busy = busy,
                enabled = !state.selectedInstalling,
                modifier = Modifier.onSizeChanged { playWidth = it.width },
            )
        },
        modifier = modifier,
    ) {
        val density = LocalDensity.current
        val roomBesidePlay = maxWidth - with(density) { playWidth.toDp() } - FloatingBarGap - 16.dp
        val cramped = roomBesidePlay - 48.dp - 56.dp < with(density) { LaunchBarMinNameSp.sp.toDp() }
        val concise = roomBesidePlay < 200.dp
        val rowMax = if (cramped) roomBesidePlay else roomBesidePlay - 44.dp
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .widthIn(max = rowMax)
                .clip(CircleShape)
                .focusRing(CircleShape)
                .clickable(onClickLabel = stringResource(R.string.home_open_instance, instance.name)) { onOpen(instance.id) }
                .padding(Space.xs),
        ) {
            if (!cramped) {
                InstanceIconView(instance, size = Scale.RowIcon)
                Spacer(Modifier.size(Space.s))
            }
            Column(Modifier.weight(1f)) {
                Text(instance.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!cramped) PlayTimeLine(instance.lastPlayedEpochMs, state.selectedPlayedMs, forceShort = concise)
            }
        }
        if (!cramped) {
            Box {
                InlineIcon(Icons.Filled.MoreVert, stringResource(R.string.instance_menu_more, instance.name), { menuOpen = true })
                InstanceMenu(instance.id, menu, menuOpen) { menuOpen = false }
            }
        }
    }
}

/** "Played 3 h 20 min · last played Tuesday", or "Played 3 h · Tue" once the long form overflows its line or space is tight. */
@Composable
private fun PlayTimeLine(lastPlayed: Long?, playedMs: Long, forceShort: Boolean = false) {
    val full = playTimeText(lastPlayed, playedMs, short = false)
    val short = playTimeText(lastPlayed, playedMs, short = true)
    var useShort by remember(full) { mutableStateOf(false) }
    Text(
        if (forceShort || useShort) short else full,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!forceShort && !useShort && it.hasVisualOverflow) useShort = true },
    )
}

@Composable
private fun playTimeText(lastPlayed: Long?, playedMs: Long, short: Boolean): String {
    val duration = playedText(playedMs, short)
    val day = lastPlayed?.let { dayText(it, short) }
    return when {
        duration != null && day != null -> stringResource(if (short) R.string.home_played_short else R.string.home_played_full, duration, day)
        duration != null -> stringResource(R.string.home_played, duration)
        day != null -> stringResource(R.string.home_last_played, day)
        else -> stringResource(R.string.home_never_played)
    }
}

@Composable
private fun dayText(epochMs: Long, short: Boolean): String {
    val zone = ZoneId.systemDefault()
    val locale = LocalConfiguration.current.locales[0]
    val then = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val days = ChronoUnit.DAYS.between(then, today)
    return when {
        days <= 0 -> stringResource(R.string.day_today)
        days == 1L -> stringResource(R.string.day_yesterday)
        days < 7 -> then.dayOfWeek.getDisplayName(if (short) TextStyle.SHORT else TextStyle.FULL, locale)
        else -> {
            val skeleton = if (short || then.year == today.year) "MMMd" else "MMMdyyyy"
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(then)
        }
    }
}

/** Opens the controller settings; a dot shows while a controller is connected. */
@Composable
private fun ControllerButton(onClick: () -> Unit) {
    val context = LocalContext.current
    val pads by remember(context) { PadDevices.flow(context) }.collectAsStateWithLifecycle(remember { PadDevices.connected() })
    BadgedIconAction(
        Icons.Filled.Gamepad, stringResource(R.string.controller_title), onClick,
        dot = pads.isNotEmpty(), dotLabel = stringResource(R.string.controller_connected_badge),
    )
}
