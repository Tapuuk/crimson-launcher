package com.phonelauncher.app.ui.crash

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BottomActionBar
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.MainSplitButton
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.logs.LogUploadDialogs
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.CodeText
import com.phonelauncher.app.ui.text.codeText
import com.phonelauncher.app.ui.text.fixDoneLabel
import com.phonelauncher.app.ui.text.fixLabel
import com.phonelauncher.app.ui.text.isApplicable
import com.phonelauncher.core.model.CauseKind
import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.Suspect
import com.phonelauncher.core.model.relatedFixes
import kotlinx.coroutines.launch

class CrashActions(
    val onBack: () -> Unit,
    val onApply: (Fix) -> Unit,
    val onUndo: (FixRecord) -> Unit,
    val onShare: () -> Unit,
    val onPlayAgain: () -> Unit,
    val onRetry: () -> Unit,
    val onPlayWith: (Fix) -> Unit = {},
    val onOpenVersion: () -> Unit = {},
    val onOpenLog: (() -> Unit)? = null,
    val onUpload: () -> Unit = {},
)

@Composable
fun CrashRoute(vm: CrashViewModel, onBack: () -> Unit, onOpenVersion: () -> Unit = {}, onOpenLog: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val res = LocalResources.current
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is CrashEvent.Applied -> launch {
                    val text = res.fixDoneLabel(e.record.fix) { vm.state.value.modNames[it] ?: it }
                    val r = snackbar.showSnackbar(text, actionLabel = res.getString(R.string.undo), duration = SnackbarDuration.Long)
                    if (r == SnackbarResult.ActionPerformed) vm.undo(e.record)
                }
                is CrashEvent.Undone -> launch {
                    snackbar.showSnackbar(
                        if (e.notRestored.isEmpty()) res.getString(R.string.fix_undone)
                        else res.getString(R.string.fix_undone_missing, e.notRestored.joinToString()),
                        withDismissAction = e.notRestored.isNotEmpty(),
                        duration = if (e.notRestored.isEmpty()) SnackbarDuration.Short else SnackbarDuration.Long,
                    )
                }
                CrashEvent.FixFailed -> launch { snackbar.showSnackbar(res.getString(R.string.crash_fix_failed)) }
                is CrashEvent.Busy -> launch {
                    snackbar.showSnackbar(res.getString(if (e.gameRunning) R.string.content_game_running else R.string.content_instance_busy))
                }
                is CrashEvent.ShareReady -> launch {
                    if (!Share.file(context, e.file)) snackbar.showSnackbar(res.getString(R.string.crash_share_failed))
                }
                CrashEvent.ShareFailed -> launch { snackbar.showSnackbar(res.getString(R.string.crash_share_failed)) }
                CrashEvent.Played -> onBack()
            }
        }
    }
    CrashScreen(state, snackbar, CrashActions(onBack, vm::apply, vm::undo, vm::share, { vm.playAgain(); onBack() }, vm::load, vm::playWith, onOpenVersion, onOpenLog, vm.upload::start))
    val upload by vm.upload.ui.collectAsStateWithLifecycle()
    LogUploadDialogs(upload, vm.upload::confirm, vm.upload::dismiss, vm.upload::retry)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CrashScreen(state: CrashUiState, snackbar: SnackbarHostState, actions: CrashActions) {
    val cutout = WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    PageScaffold(
        title = state.instanceName ?: stringResource(R.string.crash_title),
        onBack = actions.onBack,
        snackbarHost = {
            SnackbarHost(
                snackbar,
                if (state.diagnosis == null) Modifier.padding(bottom = LocalLaunchCardHeight.current) else Modifier,
            )
        },
        bottomBar = {
            if (state.diagnosis != null) {
                BottomActionBar {
                    Box(Modifier.fillMaxWidth().windowInsetsPadding(cutout), contentAlignment = Alignment.Center) {
                        Box(Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxWidth()) {
                            PlayAgain(
                                modes = state.diagnosis.fixes.filter { it is Fix.SwitchRenderer || it is Fix.SwitchGraphicsApi },
                                busy = state.busyFix != null,
                                modNames = state.modNames,
                                actions = actions,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .clipToBounds()
                .windowInsetsPadding(cutout),
            contentAlignment = Alignment.TopCenter,
        ) {
            val d = state.diagnosis
            when {
                state.loading -> LoadingBox(label = stringResource(R.string.crash_reading))
                state.error || d == null -> ErrorState(stringResource(R.string.crash_error), actions.onRetry)
                else -> Column(
                    Modifier
                        .widthIn(max = Scale.PageMaxWidth)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = PageMargin)
                        .padding(top = Space.s, bottom = Space.xl),
                ) {
                    DiagnosisHero(d, state.modNames)
                    FixList(d, state, actions)
                    DetailsGroup(d, state.sharing, actions)
                }
            }
        }
    }
}

/** Play again, split with a menu that switches the graphics mode first when the diagnosis offers one. */
@Composable
private fun PlayAgain(modes: List<Fix>, busy: Boolean, modNames: Map<String, String>, actions: CrashActions) {
    val play = stringResource(R.string.crash_play_again)
    if (modes.isEmpty()) {
        MainButton(play, actions.onPlayAgain, Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow, enabled = !busy, busy = busy)
        return
    }
    MainSplitButton(
        text = play,
        icon = Icons.Filled.PlayArrow,
        onClick = actions.onPlayAgain,
        menuLabel = stringResource(R.string.crash_more_ways),
        entries = modes.map { fix ->
            MenuEntry(stringResource(R.string.crash_fix_and_play, fixLabel(fix) { modNames[it] ?: it }), Icons.Filled.PlayArrow) { actions.onPlayWith(fix) }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        busy = busy,
        fill = true,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DiagnosisHero(d: Diagnosis, names: Map<String, String>) {
    val res = LocalResources.current
    BrickCard(tone = Tone.Error) {
        Text(stringResource(R.string.crash_title), style = MaterialTheme.typography.headlineMediumEmphasized)
        Text(CodeText.resolve(res, d.titleCode, d.args, d.title, prefix = "", suffix = "_title"), style = MaterialTheme.typography.bodyLarge)
        d.suspect?.let { s ->
            // Nested corner: the card's 28 dp minus its 20 dp padding.
            val scheme = MaterialTheme.colorScheme
            Surface(color = scheme.onErrorContainer.copy(alpha = 0.10f).compositeOver(scheme.errorContainer), shape = MaterialTheme.shapes.small) {
                // The chip wraps under the name when both don't fit on one line.
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(Space.s),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(if (s.related) R.string.crash_related else R.string.crash_suspect, causeName(s, names)),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(end = Space.s),
                    )
                    if (!s.related) ConfidencePill(s.confidence)
                }
            }
        }
    }
}

@Composable
private fun causeName(s: Suspect, names: Map<String, String>): String {
    val what = s.target ?: s.fileName
    return when (s.kind) {
        CauseKind.MOD -> s.name ?: names[s.fileName] ?: s.fileName
        CauseKind.RESOURCE_PACK -> stringResource(R.string.crash_cause_resource_pack, what)
        CauseKind.SHADER_PACK -> stringResource(R.string.crash_cause_shader_pack, what)
        CauseKind.DATA_PACK -> stringResource(R.string.crash_cause_data_pack, what)
        CauseKind.CONFIG_FILE -> stringResource(R.string.crash_cause_config, what.substringAfterLast('/'))
        CauseKind.GAME_OPTION -> stringResource(R.string.crash_cause_option, what)
        CauseKind.WORLD -> stringResource(R.string.crash_cause_world, what)
        CauseKind.LAUNCHER -> stringResource(R.string.crash_cause_launcher)
        CauseKind.RUNTIME -> stringResource(R.string.crash_cause_java)
    }
}

@Composable
private fun ConfidencePill(c: Confidence) {
    val cs = MaterialTheme.colorScheme
    val (text, bg, fg) = when (c) {
        Confidence.HIGH -> Triple(stringResource(R.string.crash_conf_high), cs.error, cs.onError)
        Confidence.MEDIUM -> Triple(stringResource(R.string.crash_conf_medium), cs.tertiary, cs.onTertiary)
        Confidence.LOW -> Triple(stringResource(R.string.crash_conf_low), cs.surfaceContainerHighest, cs.onSurfaceVariant)
    }
    Surface(color = bg, contentColor = fg, shape = MaterialTheme.shapes.small) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs))
    }
}

private sealed interface FixRow {
    data class Apply(val fix: Fix) : FixRow
    data class Tip(val advice: Fix.Advice) : FixRow
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FixList(d: Diagnosis, state: CrashUiState, actions: CrashActions) {
    val related = d.relatedFixes()
    val applicable = d.fixes.filter { it.isApplicable() && it !in related }
    val primary = applicable.firstOrNull()
    val rows = buildList {
        applicable.drop(1).forEach { add(FixRow.Apply(it)) }
        d.fixes.filterIsInstance<Fix.Advice>().filter { it.code != UNKNOWN_CRASH }.forEach { add(FixRow.Tip(it)) }
    }
    if (primary == null && rows.isEmpty() && related.isEmpty()) {
        GroupHeader(stringResource(R.string.crash_try_these))
        SegmentedRow(
            seg = Seg.Single,
            title = stringResource(R.string.crash_no_fix),
            leading = { IconBadge(Icons.Filled.SearchOff, container = MaterialTheme.colorScheme.surfaceContainerHighest, content = MaterialTheme.colorScheme.onSurfaceVariant) },
        )
        return
    }
    if (primary != null || rows.isNotEmpty()) GroupHeader(stringResource(R.string.crash_try_these))
    if (primary != null) {
        PrimaryFix(primary, state, actions)
        if (rows.isNotEmpty()) Spacer(Modifier.height(Space.s))
    }
    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        rows.forEachIndexed { i, row ->
            val seg = Seg(i, rows.size)
            when (row) {
                is FixRow.Apply -> AlternativeFix(row.fix, seg, state, actions)
                is FixRow.Tip -> SegmentedRow(
                    seg = seg,
                    headline = { Text(codeText(row.advice.code, emptyMap(), row.advice.fallbackText), style = MaterialTheme.typography.bodyLarge) },
                    trailing = if (row.advice.code == REPAIR_GAME_FILES) ({ Icon(Icons.Filled.ChevronRight, contentDescription = stringResource(R.string.crash_open_version)) }) else null,
                    onClick = if (row.advice.code == REPAIR_GAME_FILES) actions.onOpenVersion else null,
                    leading = {
                        IconBadge(
                            Icons.Filled.Lightbulb,
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    },
                )
            }
        }
    }
    if (related.isNotEmpty()) {
        GroupHeader(stringResource(R.string.crash_might_be_related))
        Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
            related.forEachIndexed { i, fix -> AlternativeFix(fix, Seg(i, related.size), state, actions) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PrimaryFix(fix: Fix, state: CrashUiState, actions: CrashActions) {
    val record = state.applied[fix]
    val busy = state.busyFix == fix
    val swap = AppMotion.fadeThrough()
    AnimatedContent(targetState = record, contentKey = { it != null }, transitionSpec = { swap }, label = "primaryFix") { done ->
        if (done != null) {
            DoneRow(fix, done, Seg.Single, state, actions)
        } else {
            SecondaryButton(
                text = fixLabel(fix, state::installName) { state.modNames[it] ?: it },
                onClick = { actions.onApply(fix) },
                modifier = Modifier.fillMaxWidth(),
                enabled = state.busyFix == null,
                busy = busy,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AlternativeFix(fix: Fix, seg: Seg, state: CrashUiState, actions: CrashActions) {
    val record = state.applied[fix]
    val busy = state.busyFix == fix
    val swap = AppMotion.fadeThrough()
    AnimatedContent(targetState = record, contentKey = { it != null }, transitionSpec = { swap }, label = "fix") { done ->
        if (done != null) {
            DoneRow(fix, done, seg, state, actions)
        } else {
            SegmentedRow(
                seg = seg,
                title = fixLabel(fix, state::installName) { state.modNames[it] ?: it },
                leading = { IconBadge(Icons.Filled.Build) },
                trailing = if (busy) ({ LoadingIndicator(Modifier.size(Scale.InlineLoading)) }) else null,
                onClick = { actions.onApply(fix) },
                enabled = state.busyFix == null,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DoneRow(fix: Fix, record: FixRecord, seg: Seg, state: CrashUiState, actions: CrashActions) {
    SegmentedRow(
        seg = seg,
        headline = { Text(fixDoneLabel(fix) { state.modNames[it] ?: it }) },
        leading = {
            IconBadge(
                Icons.Filled.CheckCircle,
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialShapes.Cookie4Sided.toShape(),
            )
        },
        trailing = {
            RowButton(stringResource(R.string.undo), { actions.onUndo(record) }, enabled = state.busyFix == null)
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetailsGroup(d: Diagnosis, sharing: Boolean, actions: CrashActions) {
    val hasDetails = !d.suspect?.evidence.isNullOrBlank() || d.allMatches.isNotEmpty() || d.details.isNotBlank()
    var open by rememberSaveable { mutableStateOf(false) }
    val openState = remember { MutableTransitionState(open && hasDetails) }
    openState.targetState = open && hasDetails
    var shareMenu by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
    val logRow = if (actions.onOpenLog != null) 2 else 1
    val first = logRow
    val expanded = hasDetails && (open || openState.currentState || !openState.isIdle)
    val count = first + when {
        !hasDetails -> 0
        expanded -> 2
        else -> 1
    }
    Spacer(Modifier.height(Space.l))
    Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
        Box {
            SegmentedRow(
                seg = Seg(0, count),
                title = stringResource(R.string.fix_share),
                leading = { IconBadge(Icons.Filled.Share) },
                trailing = if (sharing) ({ LoadingIndicator(Modifier.size(Scale.InlineLoading)) }) else null,
                onClick = { shareMenu = true },
                enabled = !sharing,
            )
            ExpressiveMenu(
                expanded = shareMenu,
                onDismissRequest = { shareMenu = false },
                entries = listOf(
                    MenuEntry(stringResource(R.string.crash_share_file), Icons.Filled.Share) { shareMenu = false; actions.onShare() },
                    MenuEntry(stringResource(R.string.crash_share_link), Icons.Filled.CloudUpload) { shareMenu = false; actions.onUpload() },
                ),
            )
        }
        if (actions.onOpenLog != null) {
            SegmentedRow(
                seg = Seg(1, count),
                title = stringResource(R.string.crash_open_log),
                leading = { IconBadge(Icons.AutoMirrored.Filled.Notes) },
                trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                onClick = actions.onOpenLog,
            )
        }
        if (hasDetails) {
            val detailsState = stringResource(if (open) R.string.settings_phone_expanded else R.string.settings_phone_collapsed)
            val detailsAction = stringResource(if (open) R.string.settings_phone_hide else R.string.settings_phone_show)
            SegmentedRow(
                seg = Seg(first, count),
                title = stringResource(R.string.details),
                trailing = { Icon(Icons.Filled.ExpandMore, null, Modifier.rotate(angle)) },
                onClick = { open = !open },
                modifier = Modifier.semantics {
                    stateDescription = detailsState
                    onClick(label = detailsAction, action = null)
                },
            )
            AnimatedVisibility(visibleState = openState, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
                SegmentedBox(Seg(first + 1, first + 2)) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        d.suspect?.evidence?.takeIf { it.isNotBlank() }?.let {
                            Text(stringResource(R.string.crash_evidence, it), style = MaterialTheme.typography.bodyMedium)
                        }
                        if (d.allMatches.isNotEmpty()) {
                            Text(
                                stringResource(R.string.crash_matches, d.allMatches.joinToString(", ")),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (d.details.isNotBlank()) {
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small) {
                                Text(
                                    d.details,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(Space.m),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val REPAIR_GAME_FILES = "repair_game_files"
private const val UNKNOWN_CRASH = "unknown_crash"
