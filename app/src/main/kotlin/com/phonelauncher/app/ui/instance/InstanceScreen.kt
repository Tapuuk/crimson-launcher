package com.phonelauncher.app.ui.instance

import com.phonelauncher.core.model.JvmArgsText
import android.text.format.DateUtils
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.ToolbarIcon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.ui.text.playedText
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.engine.controls.LayoutShare
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.SegmentedCheckRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.GroupedMenu
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.BackButton
import com.phonelauncher.app.ui.components.BarTitle
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.PageTabs
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.ScrollAway
import com.phonelauncher.app.ui.components.scrollAway
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.FloatingBarGap
import com.phonelauncher.app.ui.components.GroupGap
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.LauncherSwitch
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.EditableIconAction
import com.phonelauncher.app.ui.instance.pages.GamePage
import com.phonelauncher.app.ui.instance.pages.GamePagesButton
import com.phonelauncher.app.ui.components.ToolbarWithPlay
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.engine.launch.LaunchArgs
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.domain.HeatHint
import com.phonelauncher.app.ui.sessions.durationText
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.VerdictBadge
import com.phonelauncher.app.ui.components.levelColors
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.ui.components.launcherTopBarScroll
import com.phonelauncher.app.ui.components.rememberHideSheet
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.components.shortWindow
import com.phonelauncher.app.ui.icons.IconHooks
import com.phonelauncher.app.ui.icons.IconPickerSheet
import com.phonelauncher.app.ui.icons.InstanceIconView
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.content.ContentPagesViewModel
import com.phonelauncher.app.ui.content.ProblemSection
import com.phonelauncher.app.ui.content.byProblem
import com.phonelauncher.app.ui.content.ProblemSectionHeader
import com.phonelauncher.core.model.isControllerMod
import com.phonelauncher.app.ui.home.ChangeGroupDialog
import com.phonelauncher.app.ui.instance.settings.ChoiceDialog
import com.phonelauncher.app.ui.instance.settings.ControlsLayoutDialog
import com.phonelauncher.app.ui.instance.settings.AccountDialog
import com.phonelauncher.app.ui.instance.settings.EnvEditor
import com.phonelauncher.app.ui.instance.settings.accountName
import com.phonelauncher.app.ui.instance.settings.JavaArgsField
import com.phonelauncher.app.ui.instance.settings.JavaDialog
import com.phonelauncher.app.ui.instance.settings.SliderDialog
import com.phonelauncher.app.ui.instance.settings.autoJava
import com.phonelauncher.app.ui.text.fixDoneLabel
import com.phonelauncher.app.ui.text.fixLabel
import com.phonelauncher.app.ui.text.graphicsApiName
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.instanceSubtitle
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.text.memoryWarningText
import com.phonelauncher.app.ui.text.text
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.app.domain.MIN_SCALE_PERCENT
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.MaxFps
import com.phonelauncher.engine.gameoptions.GameVersion
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.app.ui.instance.modpack.hasModpackPage
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.rememberCoroutineScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.launch
import com.phonelauncher.app.ui.export.ExportListDialog
import com.phonelauncher.app.ui.export.ExportListEffects
import com.phonelauncher.app.ui.export.ExportListViewModel
import com.phonelauncher.app.ui.export.exportMenuEntries
import com.phonelauncher.content.export.ExportFormat
import com.phonelauncher.content.export.ModListFormat
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererId
import kotlin.math.roundToInt
import com.phonelauncher.app.ui.components.focusRing
import com.phonelauncher.app.ui.components.BarControls

class InstanceActions(
    val onBack: (() -> Unit)?,
    val onBrowse: () -> Unit,
    val onSessions: () -> Unit,
    val onOpenMod: (String, ModSource) -> Unit,
    val onPage: (GamePage) -> Unit = {},
    val onMinecraftLog: () -> Unit = {},
    val onOtherLogs: () -> Unit = {},
    val onExport: ((ExportFormat) -> Unit)? = null,
    val onModpack: (() -> Unit)? = null,
    val onExportList: ((ModListFormat, Boolean) -> Unit)? = null,
    val onVersion: () -> Unit = {},
    val onController: () -> Unit = {},
    val contentPages: (@Composable (bottom: Dp) -> Unit)? = null,
    /** The Game tab's content, given the space under it, a way to show a message and a call for when it changed instance settings; no tab without it. */
    val gamePage: (@Composable (bottom: Dp, onMessage: (String) -> Unit, onEdited: () -> Unit) -> Unit)? = null,
    val ops: InstanceOpsHooks? = null,
    /** False when Home beside this pane already shows the ops messages. */
    val showOpsMessages: Boolean = true,
)

/** The Java, memory, display and environment settings added on top of the renderer and RAM ones. */
class LaunchSettingActions(
    val onRuntime: (Int?) -> Unit = {},
    val onMinHeap: (Int?) -> Unit = {},
    val onScale: (Int?) -> Unit = {},
    val onEnv: (Map<String, String>) -> Unit = {},
    val onJvmArgsOverride: (Boolean) -> Unit = {},
    val onEnvOverride: (Boolean) -> Unit = {},
    val onAccount: (String?) -> Unit = {},
    val onGroup: (String?) -> Unit = {},
    val onControlsLayout: (String?) -> Unit = {},
    val onImportControlsLayout: () -> Unit = {},
    val onShareControlsLayout: (String?) -> Unit = {},
    val onSaveControlsLayout: (String?) -> Unit = {},
    val onController: () -> Unit = {},
    val onSustained: (Boolean?) -> Unit = {},
)

class FileImportHooks(
    val review: FileImportUi?,
    val onPick: (PackKind?) -> Unit,
    val onToggle: (Int) -> Unit,
    val onAdd: () -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
fun InstanceRoute(vm: InstanceViewModel, importVm: FileImportViewModel, initialTab: Int, actions: InstanceActions, exportList: ExportListViewModel? = null, launch: LaunchHooks? = null, sharedId: String? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val savedIcons by vm.savedIcons.collectAsStateWithLifecycle()
    val review by importVm.review.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    val context = LocalContext.current
    val pickLayout = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importControlsLayout) }
    var savingLayout by rememberSaveable { mutableStateOf<String?>(null) }
    val saveLayout = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(LayoutShare.MIME)) { uri ->
        if (uri != null) vm.saveControlsLayout(savingLayout, res.getString(R.string.instance_controls_layout_default), uri)
    }
    val scope = rememberCoroutineScope()
    exportList?.let { list -> ExportListEffects(list) { msg -> scope.launch { snackbar.showSnackbar(msg) } } }
    LaunchedEffect(vm) { vm.refresh() }
    actions.ops?.takeIf { actions.showOpsMessages }?.let { ops -> LaunchedEffect(ops) { ops.messages.collect { msg -> launch { snackbar.showSnackbar(msg) } } } }
    val back by rememberUpdatedState(actions.onBack)
    actions.ops?.let { ops -> LaunchedEffect(ops, vm) { ops.hidden.collect { id -> if (id == vm.instanceId) back?.invoke() } } }
    var resumedBefore by remember(vm) { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        onPauseOrDispose {}
    }
    val pages = actions.contentPages?.let {
        hiltViewModel<ContentPagesViewModel, ContentPagesViewModel.Factory>(key = "pages-${vm.instanceId}", creationCallback = { f -> f.create(vm.instanceId) })
    }
    LaunchedEffect(importVm, vm, pages) {
        importVm.result.collect { r ->
            if (r is ImportResult.Mods) vm.refresh()
            pages?.refresh()
            val msg = when (r) {
                is ImportResult.Mods -> if (r.count < r.of) res.getString(R.string.browse_result_title, r.count, r.of) else res.getQuantityString(R.plurals.import_added_mods, r.count, r.count)
                is ImportResult.Packs -> res.getQuantityString(if (r.kind == PackKind.RESOURCE) R.plurals.import_added_resource else R.plurals.import_added_shader, r.count, r.count)
                ImportResult.Failed -> res.getString(R.string.import_failed)
                is ImportResult.Busy -> res.getString(if (r.gameRunning) R.string.pages_game_running else R.string.content_instance_busy)
            }
            launch { snackbar.showSnackbar(msg) }
        }
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            if (e is InstanceEvent.ShareLayout) {
                if (!Share.file(context, e.file, LayoutShare.MIME)) launch { snackbar.showSnackbar(res.getString(R.string.instance_controls_layout_share_failed)) }
                return@collect
            }
            val msg = when (e) {
                InstanceEvent.SaveFailed -> res.getString(R.string.instance_save_failed)
                InstanceEvent.LoadFailed -> res.getString(R.string.instance_load_failed)
                InstanceEvent.UndoFailed -> res.getString(R.string.crash_fix_failed)
                InstanceEvent.IconFailed -> res.getString(R.string.icon_image_failed)
                is InstanceEvent.Busy -> res.getString(if (e.gameRunning) R.string.content_game_running else R.string.content_instance_busy)
                InstanceEvent.LayoutImportFailed -> res.getString(R.string.instance_controls_layout_import_failed)
                InstanceEvent.LayoutNeedsNewerApp -> res.getString(R.string.instance_controls_layout_import_newer)
                InstanceEvent.LayoutShareFailed -> res.getString(R.string.instance_controls_layout_share_failed)
                InstanceEvent.LayoutSaved -> res.getString(R.string.instance_controls_layout_saved)
                InstanceEvent.LayoutSaveFailed -> res.getString(R.string.instance_controls_layout_save_failed)
                is InstanceEvent.LayoutImported -> res.getString(R.string.instance_controls_layout_imported, e.name)
                is InstanceEvent.ShareLayout -> return@collect
                is InstanceEvent.FixUndone ->
                    if (e.notRestored.isEmpty()) res.getString(R.string.instance_fix_undone, res.fixLabel(e.fix))
                    else res.getString(R.string.instance_fix_undone_missing, res.fixLabel(e.fix), e.notRestored.joinToString())
            }
            launch { snackbar.showSnackbar(msg) }
        }
    }
    var packKind by rememberSaveable { mutableStateOf(PackKind.RESOURCE) }
    val pickMods = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importVm.pickedMods(uris.map { it.toString() })
    }
    val pickPacks = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importVm.pickedPacks(packKind, uris.map { it.toString() })
    }
    val hooks = FileImportHooks(
        review = review,
        onPick = { kind ->
            if (kind == null) {
                pickMods.launch(arrayOf("application/java-archive", "application/x-java-archive", "application/octet-stream", "application/zip"))
            } else {
                packKind = kind
                pickPacks.launch(arrayOf("application/zip", "application/octet-stream"))
            }
        },
        onToggle = importVm::toggle,
        onAdd = importVm::addChosen,
        onDismiss = importVm::dismiss,
    )
    InstanceScreen(
        sharedId = sharedId,
        files = hooks,
        snackbar = snackbar,
        state = state,
        initialTab = initialTab,
        actions = actions,
        onToggleMod = vm::setModEnabled,
        onRenderer = vm::setRenderer,
        onApi = vm::setGraphicsApi,
        onHeapAuto = vm::setHeapAuto,
        onHeap = vm::setHeap,
        onJvmArgs = vm::setExtraJvmArgs,
        onPlay = vm::play,
        onJoinOnLaunch = vm::setJoinOnLaunch,
        launch = launch,
        onUndoFix = vm::undoFix,
        onRetry = vm::refresh,
        icons = IconHooks(
            onPick = vm::setIcon,
            onImage = vm::setIconImage,
            onFrame = vm::setIconFrame,
            onDeleteSaved = vm::deleteSavedIcon,
            onRefreshSaved = vm::refreshSavedIcons,
            savedIcons = savedIcons,
            legacyKey = vm::savedIconKeyForLegacy,
        ),
        performance = PerformanceActions(vm::setMaxFps, vm::applyHeatHint, vm::dismissHeatHint),
        launchActions = LaunchSettingActions(vm::setRuntime, vm::setMinHeap, vm::setResolutionScale, vm::setEnv, vm::setJvmArgsOverride, vm::setEnvOverride, vm::setAccount, vm::setGroup, vm::setControlsLayout,
            onImportControlsLayout = { pickLayout.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            onShareControlsLayout = { vm.shareControlsLayout(it, res.getString(R.string.instance_controls_layout_default)) },
            onSaveControlsLayout = { id ->
                savingLayout = id
                val name = state.settings?.controlsLayouts?.firstOrNull { it.id == id }?.name ?: res.getString(R.string.instance_controls_layout_default)
                saveLayout.launch(LayoutShare.fileName(name))
            },
            onController = actions.onController,
            onSustained = vm::setSustainedPerformance,
        ),
        phoneSafe = PhoneSafeActions(vm::setPhoneSafe, vm::undoPhoneSafe, vm::dismissPhoneSafe, vm::disablePhoneSafe, vm::setPhoneSafeOpen),
    )
}

class PerformanceActions(val onMaxFps: (Int?) -> Unit = {}, val onApplyHeat: () -> Unit = {}, val onDismissHeat: () -> Unit = {})

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InstanceScreen(
    state: InstanceUiState,
    initialTab: Int,
    actions: InstanceActions,
    onToggleMod: (String, Boolean) -> Unit,
    onRenderer: (RendererId?) -> Unit,
    onApi: (GraphicsApi?) -> Unit,
    onHeapAuto: (Boolean) -> Unit,
    onHeap: (Int) -> Unit,
    onJvmArgs: (String) -> Unit,
    onPlay: () -> Unit,
    files: FileImportHooks? = null,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onUndoFix: (FixRecord) -> Unit = {},
    onRetry: () -> Unit = {},
    onJoinOnLaunch: (QuickPlay?) -> Unit = {},
    launch: LaunchHooks? = null,
    icons: IconHooks? = null,
    performance: PerformanceActions = PerformanceActions(),
    launchActions: LaunchSettingActions = LaunchSettingActions(),
    phoneSafe: PhoneSafeActions = PhoneSafeActions(),
    sharedId: String? = null,
) {
    val messageScope = rememberCoroutineScope()
    val pageCount = if (actions.gamePage != null) 3 else 2
    val pager = rememberPagerState(initialPage = initialTab.coerceIn(0, pageCount - 1)) { pageCount }
    var iconSheet by rememberSaveable { mutableStateOf(false) }
    val density = LocalDensity.current
    var toolbarHeight by remember { mutableStateOf(0.dp) }
    val launchCard = LocalLaunchCardHeight.current
    val bottomSpace = toolbarHeight + FloatingBarGap * 2 + launchCard + Space.m
    val scroll = launcherTopBarScroll()
    val short = shortWindow()
    val compactSubtitle = short || density.fontScale > 1.3f
    val instance = state.instance
    val phase = when {
        state.error -> InstancePhase.Error
        state.missing -> InstancePhase.Missing
        instance != null && !state.loading -> InstancePhase.Ready
        state.loading -> InstancePhase.Loading
        else -> InstancePhase.Missing
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = LauncherSurfaces.page,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = bottomSpace)) },
        topBar = {
            Column {
            MediumTopBar(
                title = instance?.name.orEmpty(),
                subtitle = instance?.let {
                    val version = instanceSubtitle(it.name, it.minecraftVersion, it.loader, it.loaderVersion)
                    val last = it.lastPlayedEpochMs
                    val played = playedText(it.playTimeMs)
                    val sep = if (compactSubtitle) " · " else "\n"
                    when {
                        last == null -> version
                        played == null -> version + sep + stringResource(R.string.home_last_played, relativeTime(last))
                        else -> version + sep + stringResource(R.string.instance_played, played, relativeTime(last))
                    }
                },
                onBack = actions.onBack,
                scroll = scroll,
                actions = {
                    if (instance != null && icons != null) {
                        val label = stringResource(R.string.icon_change)
                        EditableIconAction(label = label, onClick = { iconSheet = true }) {
                            InstanceIconView(instance, size = Scale.Logo)
                        }
                    }
                    if (instance != null) InstanceOverflow(instance.id, instance.hasModpackPage(), actions)
                },
            )
            if (instance != null && (phase == InstancePhase.Ready || phase == InstancePhase.Loading)) {
                val tabSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
                PageTabs(
                    tabs = listOfNotNull(
                        Choice(0, stringResource(R.string.instance_tab_mods), Icons.Filled.Extension),
                        Choice(1, stringResource(R.string.instance_tab_settings), Icons.Filled.Tune),
                        actions.gamePage?.let { Choice(2, stringResource(R.string.instance_tab_game), Icons.Filled.SportsEsports) },
                    ),
                    selected = pager.targetPage,
                    onSelect = {
                        messageScope.launch {
                            pager.animateScrollToPage(it, animationSpec = tabSpec)
                        }
                    },
                )
            }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val phaseSpec = AppMotion.fadeThrough()
            AnimatedContent(phase, transitionSpec = { phaseSpec }, label = "instancePhase", modifier = Modifier.fillMaxSize()) { p ->
                when (p) {
                    InstancePhase.Loading -> LoadingBox()
                    InstancePhase.Error -> EmptyState(Icons.Filled.Warning, stringResource(R.string.error_title), stringResource(R.string.instance_load_failed), actionLabel = stringResource(R.string.try_again), onAction = onRetry)
                    InstancePhase.Missing -> EmptyState(Icons.Filled.Warning, stringResource(R.string.instance_missing_title), stringResource(R.string.instance_missing_body))
                    InstancePhase.Ready -> {
                        val away = remember { ScrollAway() }
                        val motion = MaterialTheme.motionScheme
                        LaunchedEffect(pager.settledPage) { away.animateReset(motion.defaultSpatialSpec()) }
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val maxHeaderHeight = maxHeight * 0.45f
                            Column(Modifier.fillMaxSize()) {
                                val expand = AppMotion.expandIn()
                                val collapse = AppMotion.collapseOut()
                                Column(
                                    Modifier
                                        .scrollAway(away)
                                        .heightIn(max = maxHeaderHeight)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    AnimatedVisibility(state.phoneSafeNotice, enter = expand, exit = collapse) {
                                        PhoneSafeNotice(state.phoneSafe, state.phoneSafeBusy, phoneSafe, Modifier.padding(horizontal = PageMargin).padding(top = Space.xs))
                                    }
                                    var lastShortfall by remember { mutableStateOf(state.memoryShortfall) }
                                    state.memoryShortfall?.let { lastShortfall = it }
                                    AnimatedVisibility(state.memoryShortfall != null, enter = expand, exit = collapse) {
                                        lastShortfall?.let { shortfall ->
                                            NoticeCard(Icons.Filled.Warning, memoryWarningText(shortfall), Modifier.padding(horizontal = PageMargin).padding(top = Space.xs), tone = Tone.Error)
                                        }
                                    }
                                }
                                val baseViewConfig = LocalViewConfiguration.current
                                val pagerSlop = maxOf(baseViewConfig.touchSlop * 3.5f, with(density) { 32.dp.toPx() })
                                val pagerViewConfig = remember(baseViewConfig, pagerSlop) {
                                    object : ViewConfiguration by baseViewConfig {
                                        override val touchSlop: Float get() = pagerSlop
                                    }
                                }
                                CompositionLocalProvider(LocalViewConfiguration provides pagerViewConfig) {
                                    HorizontalPager(pager, Modifier.weight(1f).nestedScroll(away.connection)) { t ->
                                        CompositionLocalProvider(LocalViewConfiguration provides baseViewConfig) {
                                            when (t) {
                                                0 -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                                    val hasPhoneSafeOff = instance?.loader != Loader.VANILLA && state.phoneSafe.any { it.kind == PhoneSafeKind.OFF }
                                                    AnimatedVisibility(hasPhoneSafeOff, enter = expand, exit = collapse) {
                                                        PhoneSafeSection(state.phoneSafe, state.phoneSafeOpen, state.phoneSafeBusy, phoneSafe, Modifier.widthIn(max = Scale.PageMaxWidth))
                                                    }
                                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                                        actions.contentPages?.let { it(bottomSpace) } ?: ModsTab(state, actions, onToggleMod, bottomSpace)
                                                    }
                                                }
                                                2 -> actions.gamePage?.invoke(bottomSpace, { msg -> messageScope.launch { snackbar.showSnackbar(msg) } }, onRetry)
                                                else -> SettingsTab(state, bottomSpace, onRenderer, onApi, onHeapAuto, onHeap, onJvmArgs, onUndoFix, launchActions, actions.onVersion, onJoinOnLaunch, launch, performance, phoneSafe)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            var lastInstance by remember { mutableStateOf(instance) }
            if (instance != null) lastInstance = instance
            AnimatedVisibility(
                visible = instance != null,
                enter = AppMotion.riseIn(),
                exit = AppMotion.sinkOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                val barInstance = lastInstance ?: return@AnimatedVisibility
                val busy = state.launch is LaunchState.Working || state.launch is LaunchState.NoPicture || state.launch is LaunchState.Hung
                ToolbarWithPlay(
                    play = {
                        LaunchAsPlayButton(stringResource(R.string.play_named, barInstance.name), onPlay, launch?.launchAs, barInstance, busy = busy)
                    },
                    modifier = Modifier
                        .padding(bottom = FloatingBarGap + launchCard)
                        .reportHeight(density) { toolbarHeight = it },
                ) {
                    if (pager.targetPage == 0) {
                        if (barInstance.loader != Loader.VANILLA) {
                            ToolbarIcon(Icons.Filled.Add, stringResource(R.string.instance_add_mods), actions.onBrowse)
                        }
                        if (files != null) AddFromFilesButton(barInstance.loader != Loader.VANILLA, files.onPick)
                    }
                    GamePagesButton(actions.onPage)
                }
            }
        }
    }
    files?.review?.let { review -> ImportReviewSheet(review, files) }
    if (iconSheet && instance != null && icons != null) IconPickerSheet(instance, icons, onDismiss = { iconSheet = false })
}

/** Medium flexible bar with an emphasized title; it grows with the font size so big text still fits. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MediumTopBar(title: String, subtitle: String?, onBack: (() -> Unit)?, scroll: TopAppBarScrollBehavior, actions: @Composable RowScope.() -> Unit = {}) {
    val grow = 1f + (LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f) * 0.35f
    val colors = TopAppBarDefaults.topAppBarColors(containerColor = LauncherSurfaces.page, scrolledContainerColor = LauncherSurfaces.page)
    if (shortWindow()) {
        TopAppBar(
            title = { BarTitle(title, maxLines = 1) },
            subtitle = { subtitle?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            navigationIcon = { onBack?.let { BackButton(it) } },
            actions = { BarControls { actions() } },
            expandedHeight = TopAppBarDefaults.TopAppBarExpandedHeight * grow,
            colors = colors,
            scrollBehavior = scroll,
        )
        return
    }
    val base = if (subtitle != null) TopAppBarDefaults.MediumFlexibleAppBarWithSubtitleExpandedHeight else TopAppBarDefaults.MediumFlexibleAppBarWithoutSubtitleExpandedHeight
    MediumFlexibleTopAppBar(
        title = { BarTitle(title, maxLines = 2) },
        subtitle = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        navigationIcon = { onBack?.let { BackButton(it) } },
        actions = { BarControls { actions() } },
        expandedHeight = base * grow,
        colors = colors,
        scrollBehavior = scroll,
    )
}

/** Until the instance menu and hub land, Modpack, Export and Export list live in this overflow. */
@Composable
private fun InstanceOverflow(instanceId: String, managed: Boolean, actions: InstanceActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var listOpen by rememberSaveable { mutableStateOf(false) }
    val close = { open = false; exportOpen = false }
    Box {
        IconAction(Icons.Filled.MoreVert, stringResource(R.string.export_more), { open = true })
        val ops = actions.ops
        val groups = if (exportOpen) {
            listOf(actions.onExport?.let { export -> exportMenuEntries { f -> close(); export(f) } }.orEmpty())
        } else {
            listOf(
                listOfNotNull(
                    ops?.let { MenuEntry(stringResource(R.string.instance_rename), Icons.Filled.DriveFileRenameOutline) { close(); it.rename(instanceId) } },
                    ops?.let { MenuEntry(stringResource(R.string.instance_copy), Icons.Filled.ContentCopy) { close(); it.copy(instanceId) } },
                ),
                listOfNotNull(
                    actions.onModpack?.takeIf { managed }?.let { go -> MenuEntry(stringResource(R.string.modpack_title)) { close(); go() } },
                    actions.onExport?.let { MenuEntry(stringResource(R.string.export_menu), Icons.Filled.Archive) { exportOpen = true } },
                    actions.onExportList?.let { MenuEntry(stringResource(R.string.export_list), Icons.Filled.IosShare) { close(); listOpen = true } },
                    MenuEntry(stringResource(R.string.logs_minecraft_log), Icons.AutoMirrored.Filled.Notes) { close(); actions.onMinecraftLog() },
                    MenuEntry(stringResource(R.string.logs_other_logs), Icons.Filled.FolderOpen) { close(); actions.onOtherLogs() },
                    MenuEntry(stringResource(R.string.sessions_title), Icons.AutoMirrored.Filled.ShowChart) { close(); actions.onSessions() },
                ),
                listOfNotNull(
                    ops?.let { MenuEntry(stringResource(R.string.instance_create_shortcut), Icons.Filled.AddToHomeScreen) { close(); it.createShortcut(instanceId) } },
                    ops?.let { MenuEntry(stringResource(R.string.instance_open_folder), Icons.Filled.Folder) { close(); it.openFolder(instanceId) } },
                ),
                listOfNotNull(
                    ops?.let { MenuEntry(stringResource(R.string.instance_delete), Icons.Filled.Delete, destructive = true) { close(); it.delete(instanceId) } },
                ),
            ).filter { it.isNotEmpty() }
        }
        GroupedMenu(expanded = open, onDismissRequest = close, groups = groups)
    }
    if (listOpen) actions.onExportList?.let { ExportListDialog(onExport = it, onDismiss = { listOpen = false }) }
}

@Composable
private fun AddFromFilesButton(mods: Boolean, onPick: (PackKind?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIcon(Icons.Filled.FileOpen, stringResource(R.string.import_from_files), { open = true })
        val pick = { kind: PackKind? -> open = false; onPick(kind) }
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = listOfNotNull(
                if (mods) MenuEntry(stringResource(R.string.import_mods), Icons.Filled.Extension) { pick(null) } else null,
                MenuEntry(stringResource(R.string.import_resource_packs), Icons.Filled.Palette) { pick(PackKind.RESOURCE) },
                MenuEntry(stringResource(R.string.import_shader_packs), Icons.Filled.WbSunny) { pick(PackKind.SHADER) },
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ImportReviewSheet(review: FileImportUi, files: FileImportHooks) {
    BrickSheet(files.onDismiss, title = stringResource(R.string.import_review_title), dismissible = !review.adding, verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        val hide = rememberHideSheet()
        Text(
            stringResource(R.string.import_review_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        if (review.skippedNotJar > 0) {
            Text(
                pluralStringResource(R.plurals.import_skipped, review.skippedNotJar, review.skippedNotJar),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = Space.m),
            )
        }
        review.items.forEachIndexed { i, item ->
            val enabled = !item.failed && !item.scanning && !review.adding
            SegmentedCheckRow(
                seg = Seg(i, review.items.size),
                checked = item.selected,
                onCheckedChange = { files.onToggle(i) },
                headline = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                enabled = enabled,
                leading = {
                    if (item.scanning) LoadingIndicator(Modifier.size(Scale.RowIcon))
                    else VerdictBadge(item.verdict?.level ?: Level.UNKNOWN, compact = true)
                },
                supporting = {
                    when {
                        item.failed -> Text(stringResource(R.string.import_copy_failed))
                        item.scanning -> Text(stringResource(R.string.import_scanning))
                        else -> item.verdict?.reasons?.firstOrNull()?.let { Text(it.text(), maxLines = 2) }
                    }
                },
            )
        }
        if (review.adding) LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(Space.s))
        val cancel = @Composable { m: Modifier ->
            SecondaryButton(stringResource(R.string.cancel), hide, m, enabled = !review.adding)
        }
        val add = @Composable { m: Modifier ->
            MainButton(pluralStringResource(R.plurals.import_add_n, review.chosen.size, review.chosen.size), files.onAdd, m, enabled = review.ready && review.chosen.isNotEmpty())
        }
        if (LocalDensity.current.fontScale > 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.fillMaxWidth().padding(top = Space.l)) {
                add(Modifier.fillMaxWidth())
                cancel(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.fillMaxWidth().padding(top = Space.l)) {
                cancel(Modifier.weight(1f))
                add(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ModsTab(state: InstanceUiState, actions: InstanceActions, onToggle: (String, Boolean) -> Unit, bottomSpace: Dp) {
    val instance = state.instance ?: return
    when {
        instance.loader == Loader.VANILLA -> EmptyState(Icons.Filled.Extension, stringResource(R.string.instance_vanilla_title), stringResource(R.string.instance_vanilla_body))
        state.mods.isEmpty() -> EmptyState(
            Icons.Filled.Extension,
            stringResource(R.string.instance_no_mods_title),
            stringResource(R.string.instance_no_mods_body),
            actionLabel = stringResource(R.string.instance_add_mods),
            onAction = actions.onBrowse,
        )
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = bottomSpace),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
            ) {
            item(key = "summary") {
                val summary = pluralStringResource(R.plurals.mod_count, state.mods.size, state.mods.size)
                val warned = state.count(Level.RISKY) + state.count(Level.BROKEN)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    modifier = Modifier.padding(start = Space.xs, end = Space.xs, top = Space.xs, bottom = Space.m),
                ) {
                    Text(
                        if (state.off == 0) summary else stringResource(R.string.instance_mods_summary_off, summary, state.off),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (warned > 0) {
                        val colors = levelColors(if (state.count(Level.BROKEN) > 0) Level.BROKEN else Level.RISKY)
                        Surface(color = colors.container, contentColor = colors.content, shape = CircleShape) {
                            Text(
                                pluralStringResource(R.plurals.instance_mods_warning, warned, warned),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
                            )
                        }
                    }
                }
            }
            val sections = state.mods.byProblem({ it.verdict.isControllerMod }) { it.verdict?.level }
            for ((section, rows) in sections) {
                if (sections.size > 1 || section != ProblemSection.OTHER) item(key = "problem-${section.name}") {
                    Box(with(AppMotion) { itemPlacement() }) { ProblemSectionHeader(section, rows.size, first = section == sections.first().first) }
                }
                itemsIndexed(rows, key = { _, m -> m.fileName }) { i, mod ->
                    ModRow(
                        mod,
                        state.nameOf(mod),
                        Seg(i, rows.size),
                        onToggle,
                        onOpen = mod.metadata?.let { m -> m.projectId?.let { id -> { actions.onOpenMod(id, m.source) } } },
                        modifier = with(AppMotion) { itemPlacement() },
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun ModRow(mod: InstalledMod, name: String, seg: Seg, onToggle: (String, Boolean) -> Unit, onOpen: (() -> Unit)?, modifier: Modifier = Modifier) {
    val alpha by animateFloatAsState(if (mod.enabled) 1f else 0.55f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "modAlpha")
    val switchLabel = stringResource(R.string.instance_mod_switch, name)
    SegmentedRow(
        seg = seg,
        headline = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supporting = mod.metadata?.version?.let { v -> { Text(v, maxLines = 1) } },
        leading = mod.verdict?.level?.takeIf { it == Level.RISKY || it == Level.BROKEN }?.let { level -> { VerdictBadge(level, compact = true) } },
        trailing = {
            LauncherSwitch(
                checked = mod.enabled,
                onCheckedChange = { onToggle(mod.fileName, it) },
                modifier = Modifier.semantics { contentDescription = switchLabel },
            )
        },
        onClick = onOpen,
        modifier = modifier.alpha(alpha),
    )
}

private enum class WhyTopic { MODE, API, RAM, JVM }

private fun List<Reason>.firstFor(topic: WhyTopic): List<Reason> {
    val (hit, rest) = partition { it.isAbout(topic) }
    return hit + rest
}

private fun Reason.isAbout(topic: WhyTopic): Boolean {
    val words = when (topic) {
        WhyTopic.MODE -> listOf("renderer", "mode")
        WhyTopic.API -> listOf("api", "vulkan", "opengl")
        WhyTopic.RAM -> listOf("heap", "ram", "mem")
        WhyTopic.JVM -> listOf("jvm", "gc", "flag")
    }
    return words.any { code.contains(it, ignoreCase = true) }
}

/** A group title with an info button at its end. */
@Composable
private fun HeaderWithWhy(text: String, onWhy: () -> Unit, first: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = if (first) 0.dp else GroupGap),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = LauncherColors.accentText,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        InfoButton(onClick = onWhy)
    }
}

/** At large font sizes a row's button goes under its text, so the title keeps the row's width. */
@Composable
private fun largeText() = LocalDensity.current.fontScale > 1.3f

@Composable
private fun TextThenButton(text: String, button: @Composable () -> Unit) {
    if (!largeText()) {
        Text(text)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(text)
        button()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsTab(
    state: InstanceUiState,
    bottomSpace: Dp,
    onRenderer: (RendererId?) -> Unit,
    onApi: (GraphicsApi?) -> Unit,
    onHeapAuto: (Boolean) -> Unit,
    onHeap: (Int) -> Unit,
    onJvmArgs: (String) -> Unit,
    onUndoFix: (FixRecord) -> Unit,
    launch: LaunchSettingActions,
    onVersion: () -> Unit,
    onJoinOnLaunch: (QuickPlay?) -> Unit,
    hooks: LaunchHooks?,
    performance: PerformanceActions,
    phoneSafe: PhoneSafeActions,
) {
    val ui = state.settings ?: return
    val instance = state.instance ?: return
    var why by rememberSaveable { mutableStateOf<WhyTopic?>(null) }
    var pickMode by rememberSaveable { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<LaunchDialog?>(null) }
    var sustainedWhy by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    val auto = ui.settings.heapMbOverride == null
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = bottomSpace),
        verticalArrangement = Arrangement.spacedBy(SegmentGap),
        modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize().imePadding(),
    ) {
        item(key = "version") {
            SegmentedRow(
                seg = Seg(0, 3),
                headline = { Text(stringResource(R.string.version_title)) },
                supporting = {
                    Text(
                        if (instance.loader == Loader.VANILLA) instance.minecraftVersion
                        else stringResource(R.string.instance_subtitle, instance.minecraftVersion, listOfNotNull(loaderName(instance.loader), instance.loaderVersion).joinToString(" ")),
                    )
                },
                leading = { IconBadge(Icons.Filled.Update) },
                trailing = { Icon(Icons.Filled.ChevronRight, contentDescription = null) },
                onClick = onVersion,
            )
        }
        item(key = "account") {
            val picked = ui.settings.accountId
            val playAs = state.playAs
            SegmentedRow(
                seg = Seg(1, 3),
                headline = { Text(stringResource(R.string.instance_play_as)) },
                supporting = {
                    Text(
                        when {
                            picked != null && playAs?.id == picked -> accountName(playAs)
                            else -> listOfNotNull(
                                state.defaultAccount?.let { stringResource(R.string.instance_play_as_default_named, accountName(it)) }
                                    ?: stringResource(R.string.instance_play_as_no_default),
                                stringResource(
                                    if (state.defaultAccount != null) R.string.instance_play_as_signed_out else R.string.instance_play_as_signed_out_no_default,
                                ).takeIf { picked != null },
                            ).joinToString("\n")
                        },
                    )
                },
                leading = { IconBadge(Icons.Filled.AccountCircle) },
                onClick = { dialog = LaunchDialog.ACCOUNT },
            )
        }
        item(key = "group") {
            SegmentedRow(
                seg = Seg(2, 3),
                headline = { Text(stringResource(R.string.instance_group)) },
                supporting = { Text(ui.settings.group ?: stringResource(R.string.group_none)) },
                leading = { IconBadge(Icons.Filled.Folder) },
                onClick = { dialog = LaunchDialog.GROUP },
            )
        }
        item(key = "mode-header") { HeaderWithWhy(stringResource(R.string.graphics_mode), onWhy = { why = WhyTopic.MODE }) }
        item(key = "mode") {
            val override = ui.settings.rendererOverride
            val change = @Composable { RowButton(stringResource(R.string.change), onClick = { pickMode = true }) }
            SegmentedRow(
                seg = Seg.Single,
                headline = { Text(if (override == null) stringResource(R.string.auto_recommended) else graphicsModeName(override)) },
                supporting = {
                    val text = when {
                        override == null -> graphicsModeName(ui.auto.renderer)
                        ui.unrunnablePick != null -> stringResource(R.string.launch_pick_cant_run, graphicsModeName(override), ui.unrunnablePick.minecraftVersion)
                        else -> stringResource(R.string.instance_auto_would_pick, graphicsModeName(ui.auto.renderer))
                    }
                    TextThenButton(text, change)
                },
                leading = { IconBadge(Icons.Filled.AutoAwesome) },
                trailing = change.takeUnless { largeText() },
                onClick = { pickMode = true },
            )
        }
        item(key = "ram-header") { HeaderWithWhy(stringResource(R.string.instance_memory), onWhy = { why = WhyTopic.RAM }) }
        item(key = "ram-auto") {
            SegmentedSwitchRow(
                seg = Seg(0, 3),
                title = stringResource(R.string.auto_recommended),
                body = ui.defaults.maxHeapMb?.let { stringResource(R.string.instance_from_defaults, megabytesText(it)) } ?: megabytesText(ui.heapDefault),
                checked = auto,
                onCheckedChange = onHeapAuto,
                leading = { IconBadge(Icons.Filled.Memory) },
            )
        }
        item(key = "ram-value") { RamValue(Seg(1, 3), ui, auto, onHeap) }
        item(key = "ram-min") {
            val own = ui.settings.minHeapMbOverride
            val global = ui.defaults.minHeapMb
            SegmentedRow(
                seg = Seg(2, 3),
                headline = { Text(stringResource(R.string.instance_min_memory)) },
                supporting = {
                    Text(
                        when {
                            own != null -> megabytesText(own)
                            global != null -> stringResource(R.string.instance_from_defaults, megabytesText(global))
                            else -> stringResource(R.string.instance_min_memory_auto)
                        },
                    )
                },
                leading = { IconBadge(Icons.Filled.Memory) },
                onClick = { dialog = LaunchDialog.MIN_MEMORY },
            )
        }
        item(key = "java-header") { GroupHeader(stringResource(R.string.instance_java)) }
        item(key = "java") {
            val own = ui.settings.runtimeOverride
            SegmentedRow(
                seg = Seg.Single,
                headline = { Text(stringResource(R.string.instance_java_runtime)) },
                supporting = {
                    Text(
                        own?.let { stringResource(R.string.instance_java_version, it) }
                            ?: if (ui.javaRaisedBy.isEmpty()) stringResource(R.string.instance_java_auto, autoJava(ui.javaRequired))
                            else stringResource(R.string.instance_java_auto_mods, autoJava(ui.javaRequired), ui.javaRaisedBy.take(MAX_JAVA_MODS).joinToString(", ") + if (ui.javaRaisedBy.size > MAX_JAVA_MODS) ", …" else ""),
                    )
                },
                leading = { IconBadge(Icons.Filled.Coffee) },
                onClick = { dialog = LaunchDialog.JAVA },
            )
        }
        item(key = "display-header") { GroupHeader(stringResource(R.string.instance_display)) }
        item(key = "scale") {
            val own = ui.settings.resolutionScalePercent
            val global = ui.defaults.resolutionScalePercent
            SegmentedRow(
                seg = if (ui.sustainedSupported) Seg(0, 2) else Seg.Single,
                headline = { Text(stringResource(R.string.instance_resolution_scale)) },
                supporting = {
                    Text(
                        when {
                            own != null -> stringResource(R.string.percent, own)
                            global != null -> stringResource(R.string.instance_from_defaults, stringResource(R.string.percent, global))
                            else -> stringResource(R.string.auto_value, stringResource(R.string.percent, autoScalePercent(ui)))
                        },
                    )
                },
                leading = { IconBadge(Icons.Filled.AspectRatio) },
                onClick = { dialog = LaunchDialog.SCALE },
            )
        }
        if (ui.sustainedSupported) {
            item(key = "sustained") {
                SegmentedRow(
                    seg = Seg(1, 2),
                    headline = { Text(stringResource(R.string.sustained_performance)) },
                    supporting = { Text(sustainedLabel(ui.settings.sustainedPerformance, ui.defaults.sustainedPerformance, ui.auto.display.sustainedPerformance)) },
                    leading = { IconBadge(Icons.Filled.Thermostat) },
                    trailing = { InfoButton(onClick = { sustainedWhy = true }) },
                    onClick = { dialog = LaunchDialog.SUSTAINED },
                )
            }
        }
        state.heat?.let { hint -> item(key = "heat") { HeatCard(hint, performance) } }
        if (!GameVersion(instance.minecraftVersion).known) {
            MaxFps.key(instance.minecraftVersion)?.let { key ->
                item(key = "fps-header") { GroupHeader(stringResource(R.string.instance_max_fps)) }
                item(key = "fps") { MaxFpsChoice(ui.settings.maxFps, key == MaxFps.LEGACY_KEY, performance.onMaxFps) }
            }
        }
        item(key = "controls-header") { GroupHeader(stringResource(R.string.instance_controls)) }
        item(key = "controls-layout") {
            val own = ui.settings.controlsLayout
            SegmentedRow(
                seg = Seg(0, 2),
                headline = { Text(stringResource(R.string.instance_controls_layout)) },
                supporting = {
                    Text(ui.controlsLayouts.firstOrNull { it.id == own }?.name ?: stringResource(R.string.instance_controls_layout_default))
                },
                leading = { IconBadge(Icons.Filled.Gamepad) },
                onClick = { dialog = LaunchDialog.CONTROLS },
            )
        }
        item(key = "controls-controller") {
            SegmentedRow(
                seg = Seg(1, 2),
                headline = { Text(stringResource(R.string.controller_title)) },
                leading = { IconBadge(Icons.Filled.SportsEsports) },
                onClick = launch.onController,
            )
        }
        if (instance.loader != Loader.VANILLA) phoneSafeSettings(ui.settings.turnOffCrashingMods, state.phoneSafeBusy, phoneSafe)
        if (state.fixes.isNotEmpty()) {
            item(key = "fixes-header") { GroupHeader(stringResource(R.string.instance_fixes_title)) }
            itemsIndexed(state.fixes, key = { _, f -> "fix-${f.id}" }) { i, record ->
                val undo = @Composable {
                    if (state.busyFixId == record.id) LoadingIndicator(Modifier.size(Scale.RowIcon))
                    else RowButton(stringResource(R.string.undo), onClick = { onUndoFix(record) }, enabled = state.busyFixId == null)
                }
                SegmentedRow(
                    seg = Seg(i, state.fixes.size),
                    headline = { Text(fixDoneLabel(record.fix)) },
                    supporting = { TextThenButton(whenAppliedText(record.appliedAtEpochMs), undo) },
                    leading = { IconBadge(Icons.Filled.Healing) },
                    trailing = undo.takeUnless { largeText() },
                )
            }
        }
        state.instance?.takeIf { LaunchArgs.canJoinServer(it.minecraftVersion) }?.let { instance ->
            item(key = "join-on-launch") {
                Box(Modifier.padding(top = GroupGap)) {
                    JoinOnLaunchRow(
                        current = ui.settings.joinOnLaunch,
                        targets = hooks?.joinTargets ?: JoinTargets(),
                        canJoinWorlds = LaunchArgs.hasQuickPlay(instance.minecraftVersion),
                        onLoad = hooks?.onLoadTargets ?: {},
                        onChange = onJoinOnLaunch,
                    )
                }
            }
        }
        item(key = "advanced") {
            Column(Modifier.padding(top = GroupGap), verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                val motion = MaterialTheme.motionScheme
                val turn by animateFloatAsState(if (advancedOpen) 180f else 0f, motion.fastSpatialSpec(), label = "advancedChevron")
                val advancedState = remember { MutableTransitionState(advancedOpen) }.apply { targetState = advancedOpen }
                val twoParts = advancedState.currentState || advancedState.targetState
                val stateDesc = stringResource(if (advancedOpen) R.string.settings_phone_expanded else R.string.settings_phone_collapsed)
                SegmentedRow(
                    seg = Seg(0, if (twoParts) 2 else 1),
                    headline = { Text(stringResource(R.string.advanced)) },
                    supporting = { Text(stringResource(R.string.instance_advanced_hint)) },
                    leading = { IconBadge(Icons.Filled.Build) },
                    trailing = { Icon(Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.rotate(turn)) },
                    modifier = Modifier.semantics { stateDescription = stateDesc },
                    onClick = { advancedOpen = !advancedOpen },
                )
                AnimatedVisibility(advancedState, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
                    AdvancedBody(ui, onApi, onJvmArgs, launch)
                }
            }
        }
    }
    }
    if (pickMode) {
        ModePicker(ui, onPick = {
            onRenderer(it)
            pickMode = false
        }, onDismiss = { pickMode = false })
    }
    when (dialog) {
        LaunchDialog.MIN_MEMORY -> SliderDialog(
            title = stringResource(R.string.instance_min_memory),
            value = ui.settings.minHeapMbOverride,
            inherited = ui.defaults.minHeapMb ?: ui.effective.heapMb,
            range = MIN_HEAP_FLOOR_MB..maxOf(ui.effective.heapMb, MIN_HEAP_FLOOR_MB + HeapPolicy.STEP_MB),
            step = HeapPolicy.STEP_MB,
            label = { megabytesText(it) },
            onSave = {
                launch.onMinHeap(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        LaunchDialog.ACCOUNT -> AccountDialog(
            selected = ui.settings.accountId?.takeIf { id -> state.accounts.any { it.id == id } },
            accounts = state.accounts,
            default = state.defaultAccount,
            onPick = launch.onAccount,
            onDismiss = { dialog = null },
        )
        LaunchDialog.GROUP -> ChangeGroupDialog(
            current = ui.settings.group,
            groups = state.groups,
            onPick = {
                launch.onGroup(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        LaunchDialog.JAVA -> JavaDialog(
            selected = ui.settings.runtimeOverride,
            required = ui.javaRequired,
            minecraftVersion = instance.minecraftVersion,
            onPick = launch.onRuntime,
            onDismiss = { dialog = null },
        )
        LaunchDialog.SCALE -> SliderDialog(
            title = stringResource(R.string.instance_resolution_scale),
            value = ui.settings.resolutionScalePercent,
            inherited = ui.defaults.resolutionScalePercent ?: autoScalePercent(ui),
            range = MIN_SCALE_PERCENT..100,
            step = 5,
            label = { stringResource(R.string.percent, it) },
            onSave = {
                launch.onScale(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        LaunchDialog.SUSTAINED -> ChoiceDialog(
            title = stringResource(R.string.sustained_performance),
            options = listOf<Boolean?>(null, true, false),
            selected = ui.settings.sustainedPerformance,
            label = { sustainedLabel(it, ui.defaults.sustainedPerformance, ui.auto.display.sustainedPerformance) },
            onPick = {
                launch.onSustained(it)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        LaunchDialog.CONTROLS -> ControlsLayoutDialog(
            selected = ui.settings.controlsLayout?.takeIf { id -> ui.controlsLayouts.any { it.id == id } },
            layouts = ui.controlsLayouts,
            onPick = launch.onControlsLayout,
            onImport = launch.onImportControlsLayout,
            onShare = launch.onShareControlsLayout,
            onSave = launch.onSaveControlsLayout,
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
    if (sustainedWhy) {
        WhySheet(
            title = stringResource(R.string.sustained_performance),
            reasons = listOf(stringResource(R.string.sustained_performance_why)),
            onDismiss = { sustainedWhy = false },
        )
    }
    why?.let { topic ->
        val title = when (topic) {
            WhyTopic.MODE -> stringResource(R.string.why_mode_title)
            WhyTopic.API -> stringResource(R.string.why_api_title)
            WhyTopic.RAM -> stringResource(R.string.why_ram_title)
            WhyTopic.JVM -> stringResource(R.string.why_jvm_title)
        }
        WhySheet(title = title, reasons = ui.auto.reasons.firstFor(topic).map { it.text() }, onDismiss = { why = null }, footer = stringResource(R.string.why_footer))
    }
}

/** The automatic choice's reason, shown in place of a Why? button. */
@Composable
private fun AutoReason(ui: InstanceSettingsUi, topic: WhyTopic) {
    val reason = ui.auto.reasons.firstOrNull { it.isAbout(topic) } ?: return
    Text(reason.text(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AdvancedBody(ui: InstanceSettingsUi, onApi: (GraphicsApi?) -> Unit, onJvmArgs: (String) -> Unit, launch: LaunchSettingActions) {
    SegmentedBox(Seg(1, 2)) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Text(stringResource(R.string.graphics_api), style = MaterialTheme.typography.titleSmallEmphasized)
            GraphicsApiChoice(ui, onApi)
            AutoReason(ui, WhyTopic.API)
            Text(
                stringResource(R.string.instance_renderer_id, ui.effective.renderer.id),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.instance_jvm_flags), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(top = Space.s))
            AutoReason(ui, WhyTopic.JVM)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.medium) {
                Text(
                    ui.auto.jvmArgs.joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(Space.m),
                )
            }
            OverrideGlobal(ui.settings.overridesJvmArgs, launch.onJvmArgsOverride)
            if (ui.settings.overridesJvmArgs) {
                JavaArgsField(ui.settings.extraJvmArgs, stringResource(R.string.instance_extra_flags), stringResource(R.string.instance_extra_flags_hint), onJvmArgs)
            } else {
                GlobalValues(JvmArgsText.join(ui.defaults.jvmArgs))
            }
            Text(stringResource(R.string.instance_env), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(top = Space.s))
            OverrideGlobal(ui.settings.overridesEnv, launch.onEnvOverride)
            if (ui.settings.overridesEnv) {
                EnvEditor(ui.settings.env, launch.onEnv, showTitle = false)
            } else {
                GlobalValues(ui.defaults.env.entries.joinToString("\n") { "${it.key}=${it.value}" })
            }
        }
    }
}

/** Prism's per-section switch: on, the instance's own values replace the global ones. */
@Composable
private fun OverrideGlobal(on: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.instance_override_global)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = Scale.TouchTarget).focusRing(MaterialTheme.shapes.small).toggleable(on, role = Role.Switch, onValueChange = onChange),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        LauncherSwitch(on, onCheckedChange = null)
    }
}

@Composable
private fun GlobalValues(text: String) {
    Text(
        if (text.isBlank()) stringResource(R.string.instance_global_none) else stringResource(R.string.instance_global_values, text),
        fontFamily = if (text.isBlank()) null else FontFamily.Monospace,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private enum class LaunchDialog { ACCOUNT, GROUP, MIN_MEMORY, JAVA, SCALE, CONTROLS, SUSTAINED }

@Composable
private fun sustainedLabel(own: Boolean?, global: Boolean?, auto: Boolean): String {
    val value = stringResource(if (own ?: global ?: auto) R.string.defaults_on else R.string.defaults_off)
    return when {
        own != null -> value
        global != null -> stringResource(R.string.instance_from_defaults, value)
        else -> stringResource(R.string.auto_value, value)
    }
}

private const val MIN_HEAP_FLOOR_MB = 256

private fun autoScalePercent(ui: InstanceSettingsUi): Int = (ui.auto.display.resolutionScale * 100).roundToInt()

@Composable
private fun relativeTime(epochMs: Long): String =
    DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RamValue(seg: Seg, ui: InstanceSettingsUi, auto: Boolean, onHeap: (Int) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Int?>(null) }
    var sliderValue by remember { mutableFloatStateOf(ui.effective.heapMb.toFloat()) }
    LaunchedEffect(ui.effective.heapMb, auto) {
        if (auto || pending == ui.effective.heapMb) pending = null
    }
    if (!dragging && pending == null) sliderValue = ui.effective.heapMb.toFloat()
    SegmentedBox(seg) {
        Text(stringResource(R.string.instance_max_memory), style = MaterialTheme.typography.titleSmallEmphasized)
        Text(
            stringResource(R.string.instance_ram_value, megabytesText(sliderValue.roundToInt())),
            style = MaterialTheme.typography.displaySmallEmphasized,
            color = LauncherColors.accentText,
        )
        AnimatedVisibility(!auto, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            Column(Modifier.padding(top = Space.s)) {
                val label = stringResource(R.string.instance_max_memory)
                LauncherSlider(
                    value = sliderValue,
                    onValueChange = {
                        dragging = true
                        pending = null
                        sliderValue = InstanceViewModel.snapHeap(it.roundToInt(), ui.heapMin, ui.heapMax).toFloat()
                    },
                    onValueChangeFinished = {
                        val target = sliderValue.roundToInt()
                        dragging = false
                        if (target != ui.effective.heapMb) {
                            pending = target
                            onHeap(target)
                        }
                    },
                    valueRange = ui.heapMin.toFloat()..ui.heapMax.toFloat(),
                    name = label,
                    valueText = megabytesText(sliderValue.roundToInt()),
                )
                Row {
                    Text(megabytesText(ui.heapMin), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(megabytesText(ui.heapMax), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        AnimatedVisibility(ui.heapTooLow, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            NoticeCard(Icons.Filled.Warning, stringResource(R.string.instance_ram_low), Modifier.padding(top = Space.m), tone = Tone.Error)
        }
    }
}

@Composable
private fun ModePicker(ui: InstanceSettingsUi, onPick: (RendererId?) -> Unit, onDismiss: () -> Unit) {
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.graphics_mode),
        text = {
            ConnectedChoice(
                options = listOf(Choice<RendererId?>(null, stringResource(R.string.instance_mode_auto), detail = stringResource(R.string.instance_auto_recommended_mode, graphicsModeName(ui.auto.renderer)))) +
                    ui.renderers.map { r ->
                        Choice<RendererId?>(r.id, graphicsModeName(r.id), detail = if (r.needsVulkan) stringResource(R.string.instance_mode_needs_vulkan) else null)
                    } +
                    listOfNotNull(
                        ui.unrunnablePick?.let { Choice<RendererId?>(it.renderer, graphicsModeName(it.renderer), detail = stringResource(R.string.instance_mode_cant_run, it.minecraftVersion)) },
                    ),
                selected = ui.settings.rendererOverride,
                onSelect = onPick,
                vertical = true,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { DialogButton(stringResource(R.string.close), onDismiss) },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MaxFpsChoice(maxFps: Int?, powerSaverOnly: Boolean, onMaxFps: (Int?) -> Unit) {
    SegmentedBox(Seg.Single) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
            ConnectedChoice(
                options = listOf(Choice<Int?>(null, stringResource(R.string.instance_max_fps_off))) +
                    HeatHint.STEPS.sorted().map { Choice<Int?>(it, it.toString()) },
                selected = maxFps,
                onSelect = onMaxFps,
            )
            if (powerSaverOnly) {
                Text(
                    stringResource(R.string.instance_max_fps_legacy, MaxFps.LEGACY_CAP_FPS),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HeatCard(hint: HeatHint, actions: PerformanceActions) {
    NoticeCard(
        Icons.Filled.Thermostat,
        stringResource(R.string.instance_heat_title),
        body = stringResource(R.string.instance_heat_body, durationText(hint.throttledMs), hint.suggestedMaxFps),
        tone = Tone.Warning,
    ) {
        SecondaryButton(stringResource(R.string.instance_heat_dismiss), actions.onDismissHeat)
        SecondaryButton(stringResource(R.string.instance_heat_set, hint.suggestedMaxFps), actions.onApplyHeat)
    }
}

@Composable
private fun GraphicsApiChoice(ui: InstanceSettingsUi, onApi: (GraphicsApi?) -> Unit) {
    ConnectedChoice(
        options = listOf(
            Choice<GraphicsApi?>(null, stringResource(R.string.auto_value, graphicsApiName(ui.auto.graphicsApi))),
            Choice<GraphicsApi?>(GraphicsApi.OPENGL, graphicsApiName(GraphicsApi.OPENGL)),
            Choice<GraphicsApi?>(GraphicsApi.VULKAN, graphicsApiName(GraphicsApi.VULKAN)),
        ),
        selected = ui.settings.graphicsApiOverride,
        onSelect = onApi,
    )
}

@Composable
private fun whenAppliedText(epochMs: Long): String =
    stringResource(R.string.instance_fix_applied_at, DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString())

private const val MAX_JAVA_MODS = 3

private enum class InstancePhase { Loading, Error, Missing, Ready }
