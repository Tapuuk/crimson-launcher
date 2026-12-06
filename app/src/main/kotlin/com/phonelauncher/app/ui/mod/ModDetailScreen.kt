package com.phonelauncher.app.ui.mod

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.instance.pages.ConfirmDialog
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.ui.browse.DataPackTargetRow
import androidx.compose.foundation.layout.RowScope
import com.phonelauncher.app.ui.components.MainSplitButton
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.components.FloatingBarGap
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.TaskProgressSheet
import com.phonelauncher.app.ui.components.toCachedShape
import com.phonelauncher.app.ui.components.toneColors
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.levelIcon
import com.phonelauncher.app.ui.text.levelLabel
import com.phonelauncher.app.ui.text.text
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.Level
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone

@Composable
fun ModDetailRoute(vm: ModDetailViewModel, onBack: () -> Unit, sharedKey: String? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    LaunchedEffect(Unit) {
        vm.installed.collect { done ->
            val title = vm.state.value.project?.title.orEmpty()
            snackbar.showSnackbar(res.getString(R.string.mod_installed_snack, title))
        }
    }
    LaunchedEffect(Unit) {
        vm.requiredFailed.collect { snackbar.showSnackbar(res.getString(R.string.mod_required_failed, it.joinToString())) }
    }
    LaunchedEffect(Unit) {
        vm.notUndone.collect { snackbar.showSnackbar(res.getString(R.string.mod_not_undone, it.joinToString())) }
    }
    LaunchedEffect(Unit) {
        vm.requiredCheckFailed.collect { snackbar.showSnackbar(res.getString(R.string.mod_required_check_failed)) }
    }
    LaunchedEffect(Unit) {
        val gameRunning = if (vm.type == null || vm.type == ProjectType.MOD) R.string.content_game_running else R.string.browse_game_running_packs
        vm.busy.collect { game -> snackbar.showSnackbar(res.getString(if (game) gameRunning else R.string.content_instance_busy)) }
    }
    LaunchedEffect(Unit) {
        vm.installFailed.collect { snackbar.showSnackbar(res.getString(R.string.create_install_error)) }
    }
    LaunchedEffect(Unit) {
        vm.removeFailed.collect { snackbar.showSnackbar(res.getString(R.string.instance_save_failed)) }
    }
    ModDetailScreen(
        state = state,
        sharedKey = sharedKey,
        snackbar = snackbar,
        onBack = onBack,
        onSelectVersion = vm::selectVersion,
        onInstall = { vm.install(force = it) },
        onDataPackTarget = vm::chooseDataPackTarget,
        onDataPackTargetsOpen = vm::refreshDataPackTargets,
        onCancel = vm::cancel,
        onRemove = vm::remove,
        onRetry = vm::load,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModDetailScreen(
    state: ModDetailUiState,
    sharedKey: String?,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSelectVersion: (String) -> Unit,
    onInstall: (force: Boolean) -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
    onDataPackTarget: (DataPackTarget) -> Unit = {},
    onDataPackTargetsOpen: () -> Unit = {},
) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.mod_remove_title, state.project?.title.orEmpty()),
            body = stringResource(R.string.mod_remove_body),
            confirm = stringResource(R.string.mod_remove),
            onConfirm = { confirmRemove = false; onRemove() },
            onDismiss = { confirmRemove = false },
        )
    }
    val safeHorizontal = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(0.dp) }
    PageScaffold(
        title = state.project?.title.orEmpty(),
        subtitle = state.project?.author?.let { stringResource(R.string.browse_by, it) },
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = (if (state.project != null) barHeight else 0.dp) + LocalLaunchCardHeight.current)) },
    ) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding).windowInsetsPadding(safeHorizontal))
            state.error || state.project == null -> ErrorState(stringResource(R.string.mod_error), onRetry, Modifier.padding(padding).windowInsetsPadding(safeHorizontal))
            else -> LazyColumn(
                contentPadding = PaddingValues(
                    start = PageMargin,
                    end = PageMargin,
                    top = padding.calculateTopPadding() + Space.s,
                    bottom = barHeight + FloatingBarGap * 2 + LocalLaunchCardHeight.current,
                ),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.fillMaxSize().windowInsetsPadding(safeHorizontal),
            ) {
                if (state.verdict.level == Level.RISKY || state.verdict.level == Level.BROKEN) item(key = "verdict") { VerdictCard(state) }
                if (state.history.isNotEmpty()) item(key = "history") { HistoryCard(state, Modifier.padding(top = Space.m)) }
                item(key = "description") {
                    Text(state.project.description, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = Space.l, bottom = Space.s))
                }
                val deps = state.selected?.dependencies.orEmpty().filter { it.kind != DependencyKind.EMBEDDED }
                if (deps.isNotEmpty()) {
                    item(key = "deps-header") { GroupHeader(stringResource(R.string.mod_dependencies)) }
                    itemsIndexed(deps) { i, d ->
                        val name = d.projectId?.let(state.dependencyTitles::get) ?: d.name ?: d.modId ?: d.projectId ?: "?"
                        DependencyRow(name, d.kind, Seg(i, deps.size))
                    }
                }
                state.dataPackTargets?.let { targets ->
                    item(key = "datapack-target") { DataPackTargetRow(targets, state.dataPackTarget, onDataPackTarget, onOpen = onDataPackTargetsOpen) }
                }
                item(key = "versions-header") { GroupHeader(stringResource(R.string.mod_versions)) }
                if (state.versions.isEmpty()) {
                    item(key = "no-versions") {
                        Text(stringResource(R.string.mod_no_versions), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                itemsIndexed(state.versions, key = { i, v -> v.versionId ?: "v-$i" }) { i, v ->
                    val selected = v.versionId == state.selected?.versionId
                    SegmentedPickRow(
                        seg = Seg(i, state.versions.size),
                        selected = selected,
                        enabled = state.step == null,
                        onClick = { v.versionId?.let(onSelectVersion) },
                        headline = { Text(v.version ?: v.versionId.orEmpty()) },
                        supporting = { Text(v.gameVersions.joinToString(", ")) },
                        selectedLabel = stringResource(R.string.mod_selected),
                    )
                }
            }
        }
        if (state.project != null) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(safeHorizontal), contentAlignment = Alignment.BottomCenter) {
                InstallBar(state, onSelectVersion, onInstall, onCancel, { confirmRemove = true }, Modifier.reportHeight(density) { barHeight = it })
            }
        }
    }
}

@Composable
private fun DependencyRow(name: String, kind: DependencyKind, seg: Seg) {
    val c = MaterialTheme.colorScheme
    val (icon, label) = when (kind) {
        DependencyKind.REQUIRED, DependencyKind.EMBEDDED -> Icons.Filled.Link to R.string.mod_dep_required
        DependencyKind.OPTIONAL -> Icons.Filled.AddCircleOutline to R.string.mod_dep_optional
        DependencyKind.INCOMPATIBLE -> Icons.Filled.Block to R.string.mod_dep_incompatible
    }
    SegmentedRow(
        seg = seg,
        title = name,
        body = stringResource(label),
        leading = {
            if (kind == DependencyKind.INCOMPATIBLE) {
                IconBadge(icon, container = c.errorContainer, content = c.onErrorContainer)
            } else {
                IconBadge(icon)
            }
        },
    )
}

/** The screen's hero: the verdict in its level colours, with the chip stacked over the title. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VerdictCard(state: ModDetailUiState) {
    val level = state.verdict.level
    val tone = when (level) {
        Level.RISKY -> Tone.Warning
        Level.BROKEN -> Tone.Broken
        Level.WORKS, Level.UNKNOWN -> Tone.Info
    }
    val colors = toneColors(tone)
    BrickCard(tone = tone) {
        if (level == Level.RISKY || level == Level.BROKEN) {
            Surface(color = colors.content, contentColor = colors.container, shape = CircleShape) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)) {
                    Icon(levelIcon(level), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(levelLabel(level), style = MaterialTheme.typography.labelLargeEmphasized)
                }
            }
        }
        val swap = AppMotion.fadeThrough()
        AnimatedContent(level, transitionSpec = { swap }, label = "verdictTitle") { l ->
            Text(stringResource(R.string.mod_verdict_title, levelLabel(l)), style = MaterialTheme.typography.titleLargeEmphasized)
        }
        val reasons = state.verdict.reasons.filter { it.level != Level.WORKS }
        if (reasons.isEmpty()) {
            Text(stringResource(R.string.mod_verdict_none), style = MaterialTheme.typography.bodyMedium)
        }
        var sources by rememberSaveable { mutableStateOf(false) }
        reasons.forEach { r ->
            Row(Modifier.semantics(mergeDescendants = true) {}) {
                Text("•  ", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clearAndSetSemantics {})
                Column {
                    Text(r.text(), style = MaterialTheme.typography.bodyMedium)
                    if (sources) Text(
                        stringResource(
                            when (r.source) {
                                ReasonSource.METADATA -> R.string.mod_source_metadata
                                ReasonSource.RULES_DB -> R.string.mod_source_rules
                                ReasonSource.DEEP_SCAN -> R.string.mod_source_scan
                                ReasonSource.LOCAL_HISTORY -> R.string.mod_source_history
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        if (reasons.isNotEmpty() && !sources) {
            SecondaryButton(stringResource(R.string.details), { sources = true })
        }
        val note = when {
            state.deepScanned -> R.string.mod_scanned
            state.installedUnchecked -> null
            state.installedFile != null -> R.string.mod_installed_not_scanned
            else -> R.string.mod_not_scanned
        }
        if (note != null) Text(stringResource(note), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val HistoryIconShape: Shape by lazy { MaterialShapes.Cookie6Sided.toCachedShape() }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val InstalledIconShape: Shape by lazy { MaterialShapes.Cookie4Sided.toCachedShape() }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HistoryCard(state: ModDetailUiState, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    BrickCard(modifier, tone = Tone.Info) {
        Row(verticalAlignment = Alignment.Top) {
            IconBadge(Icons.Filled.History, container = c.secondary, content = c.onSecondary, shape = HistoryIconShape)
            Spacer(Modifier.size(Space.l))
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(stringResource(R.string.mod_history_title), style = MaterialTheme.typography.titleSmallEmphasized)
                state.history.take(3).forEach { o ->
                    Text(
                        stringResource(
                            if (o.result == ModResult.CRASHED) R.string.mod_history_crashed else R.string.mod_history_worked,
                            graphicsModeName(o.renderer),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InstallBar(
    state: ModDetailUiState,
    onSelectVersion: (String) -> Unit,
    onInstall: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val step = state.step
    val swap = AppMotion.fadeThrough()
    AnimatedContent(
        targetState = when {
            state.blocked -> 1
            state.installedFile != null && !state.switching -> 2
            else -> 3
        },
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = { swap },
        label = "installBar",
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = LocalLaunchCardHeight.current + FloatingBarGap)
            .padding(horizontal = PageMargin),
    ) { mode ->
        val panel = Modifier.fillMaxWidth()
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (mode) {
                1 -> BrickCard(panel) {
                    Text(stringResource(R.string.mod_blocked), style = MaterialTheme.typography.bodyMedium)
                    MainButton(stringResource(R.string.mod_dont_install), onCancel, Modifier.fillMaxWidth())
                    SecondaryButton(stringResource(R.string.mod_install_anyway), { onInstall(true) }, Modifier.fillMaxWidth())
                }
                2 -> FloatingPill(PaddingValues(Space.s), stacked = LocalDensity.current.fontScale > 1.3f) {
                    // With big text the Remove button moves under the label instead of squeezing it.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Space.l),
                        verticalArrangement = Arrangement.spacedBy(Space.s),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconBadge(
                                Icons.Filled.Check,
                                container = MaterialTheme.colorScheme.primary,
                                content = MaterialTheme.colorScheme.onPrimary,
                                shape = InstalledIconShape,
                            )
                            Spacer(Modifier.size(Space.m))
                            Text(
                                stringResource(R.string.browse_installed),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SecondaryButton(stringResource(R.string.mod_remove), onRemove, destructive = true)
                    }
                }
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    val installs = state.alsoInstalls.filter { it.meta != null }.joinToString { it.title }
                    val turnsOn = state.alsoInstalls.filter { it.turnOn != null }.joinToString { it.title }
                    val lines = listOfNotNull(
                        installs.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mod_also_installs, it) },
                        turnsOn.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mod_also_turns_on, it) },
                        if (state.requiredCheckFailed) stringResource(R.string.mod_required_check_failed) else null,
                    )
                    if (lines.isNotEmpty()) {
                        BrickCard(tone = Tone.Info) {
                            Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    FloatingPill(PaddingValues(Space.s)) { InstallSplitButton(state, onSelectVersion, onInstall) }
                }
            }
        }
    }
    if (step != null) {
        TaskProgressSheet(
            title = stringResource(
                when (step) {
                    InstallStep.DOWNLOADING -> R.string.mod_step_download
                    InstallStep.CHECKING -> R.string.mod_step_check
                    else -> R.string.mod_step_install
                },
            ),
            step = state.stepTitle ?: state.project?.title,
            progress = null,
            onCancel = onCancel,
        )
    }
}

/** A vibrant floating toolbar without a FAB: a full-round pill that sizes to its row. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FloatingPill(padding: PaddingValues, stacked: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors()
    Surface(
        shape = if (stacked) MaterialTheme.shapes.extraLarge else FloatingToolbarDefaults.ContainerShape,
        color = colors.toolbarContainerColor,
        contentColor = colors.toolbarContentColor,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(padding), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun InstallSplitButton(state: ModDetailUiState, onSelectVersion: (String) -> Unit, onInstall: (Boolean) -> Unit) {
    val selected = state.selected
    MainSplitButton(
        text = when {
            state.switching -> stringResource(R.string.content_change_version)
            selected != null -> stringResource(R.string.mod_install_version, selected.version.orEmpty())
            else -> stringResource(R.string.mod_no_versions_short)
        },
        icon = Icons.Filled.Download,
        onClick = { onInstall(false) },
        menuLabel = stringResource(R.string.mod_pick_version),
        entries = state.versions.map { v ->
            MenuEntry(v.version ?: v.versionId.orEmpty(), selected = v.versionId == selected?.versionId) { v.versionId?.let(onSelectVersion) }
        },
        enabled = state.step == null && selected != null && (state.dataPackTargets == null || state.dataPackTarget != null),
        menuEnabled = state.versions.size > 1,
    )
}
