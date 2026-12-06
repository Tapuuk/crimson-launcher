package com.phonelauncher.app.ui.sessions

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentInnerCorner
import com.phonelauncher.app.ui.components.SegmentOuterCorner
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.levelColors
import com.phonelauncher.app.ui.components.segmentColors
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.exitLabel
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.app.ui.theme.LocalCrimson
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionSummary
import kotlin.math.roundToInt

val CRASH_EXITS = setOf(ExitReason.JAVA_CRASH, ExitReason.NATIVE_CRASH, ExitReason.NO_FIRST_FRAME, ExitReason.LAUNCH_FAILED, ExitReason.HUNG)

private enum class SessionsPhase { Loading, Empty, Ready }
private enum class DetailPhase { Loading, Error, Ready }

@Composable
fun SessionsRoute(vm: SessionsViewModel, onBack: () -> Unit, onOpen: (String) -> Unit, onCrash: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    SessionsScreen(state, onBack, onOpen, onCrash)
}

@Composable
fun SessionsScreen(state: SessionsUiState, onBack: () -> Unit, onOpen: (String) -> Unit, onCrash: (String) -> Unit) {
    PageScaffold(
        title = stringResource(R.string.sessions_title),
        subtitle = state.instanceName,
        onBack = onBack,
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val phase = when {
            state.loading -> SessionsPhase.Loading
            state.sessions.isEmpty() -> SessionsPhase.Empty
            else -> SessionsPhase.Ready
        }
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(phase, transitionSpec = { swap }, label = "sessionsPhase", contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) { shown ->
                when (shown) {
                    SessionsPhase.Loading -> LoadingBox()
                    SessionsPhase.Empty -> EmptyState(Icons.Filled.Insights, stringResource(R.string.sessions_empty_title), stringResource(R.string.sessions_empty_body))
                    SessionsPhase.Ready -> LazyColumn(
                        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Space.l + LocalLaunchCardHeight.current),
                        verticalArrangement = Arrangement.spacedBy(SegmentGap),
                        modifier = Modifier.widthIn(max = Scale.WidePageMaxWidth).fillMaxSize(),
                    ) {
                        itemsIndexed(state.sessions, key = { _, s -> s.dirPath }) { i, s ->
                            SessionRow(
                                s,
                                Seg(i, state.sessions.size),
                                onOpen = { onOpen(s.dirPath) },
                                onCrash = { onCrash(s.dirPath) },
                                modifier = with(AppMotion) { itemPlacement() },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SessionRow(s: SessionSummary, seg: Seg, onOpen: () -> Unit, onCrash: () -> Unit, modifier: Modifier = Modifier) {
    val crashed = s.exit?.reason in CRASH_EXITS
    val c = MaterialTheme.colorScheme
    val broken = levelColors(Level.BROKEN)
    val colors = if (crashed) {
        if (LocalCrimson.current) {
            val container = broken.container.copy(alpha = 0.22f).compositeOver(LauncherSurfaces.segment)
            ListItemDefaults.segmentedColors(
                containerColor = container,
                contentColor = c.onSurface,
                supportingContentColor = c.onSurface,
                leadingContentColor = c.onSurface,
            )
        } else {
            ListItemDefaults.segmentedColors(
                containerColor = c.errorContainer,
                contentColor = c.onErrorContainer,
                supportingContentColor = c.onErrorContainer,
                leadingContentColor = c.onErrorContainer,
            )
        }
    } else {
        segmentColors()
    }
    val exit = s.exit?.takeIf { it.reason != ExitReason.NORMAL }?.let { exitLabel(it) }
    SegmentedRow(
        seg = seg,
        modifier = modifier,
        colors = colors,
        onClick = onOpen,
        leading = { FpsBadge(s.stats?.avgFps?.takeIf { it > 0 }, crashed) },
        headline = { Text(whenText(s.startedAtEpochMs), style = MaterialTheme.typography.titleMediumEmphasized) },
        supporting = {
            Column(Modifier.padding(top = SegmentGap), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(
                    listOfNotNull(
                        s.endedAtEpochMs?.let { durationText((it - s.startedAtEpochMs).coerceAtLeast(0L)) },
                        graphicsModeName(s.renderer),
                        exit,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                s.stats?.takeIf { it.frameCount > 1 }?.let { HeadlineNumbers(it) }
                if (crashed) {
                    SecondaryButton(onClick = onCrash) { Text(stringResource(R.string.sessions_what_happened), maxLines = 1) }
                }
            }
        },
    )
}

/** Average FPS in a scalloped badge, the row's lead. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FpsBadge(fps: Double?, crashed: Boolean) {
    val c = MaterialTheme.colorScheme
    val broken = levelColors(Level.BROKEN)
    val label = stringResource(R.string.stat_fps)
    val value = fps?.roundToInt()?.toString() ?: "–"
    Surface(
        shape = MaterialShapes.Cookie6Sided.toShape(),
        color = if (crashed) broken.container else c.primaryContainer,
        contentColor = if (crashed) broken.content else c.onPrimaryContainer,
        modifier = Modifier.size(72.dp).clearAndSetSemantics { contentDescription = "$value $label" },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.padding(10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.headlineMediumEmphasized,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = MaterialTheme.typography.headlineMedium.fontSize),
            )
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize))
        }
    }
}

@Composable
private fun HeadlineNumbers(stats: SessionStats) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Headline(stats.low1PctFps.roundToInt().toString(), stringResource(R.string.stat_low1))
        Headline(stats.stutterCount.toString(), stringResource(R.string.stat_stutters))
        Headline(stringResource(R.string.stat_ms, stats.longestFrameMs.roundToInt()), stringResource(R.string.stat_longest))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Headline(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMediumEmphasized)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun SessionDetailRoute(vm: SessionDetailViewModel, onBack: () -> Unit, onCrash: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val res = LocalResources.current
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            val ok = e is DetailEvent.ShareReady && Share.file(context, e.file)
            if (!ok) snackbar.showSnackbar(res.getString(R.string.crash_share_failed))
        }
    }
    SessionDetailScreen(state, snackbar, onBack, vm::share, vm::load, onCrash = { onCrash(vm.sessionDir) })
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SessionDetailScreen(
    state: SessionDetailUiState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit,
    onCrash: () -> Unit,
) {
    val s = state.summary
    PageScaffold(
        title = s?.let { whenText(it.startedAtEpochMs) } ?: stringResource(R.string.session_title),
        subtitle = s?.let { listOf(exitLabel(it.exit), graphicsModeName(it.renderer)).joinToString(" · ") },
        onBack = onBack,
        actions = {
            if (state.sharing) {
                Box(Modifier.padding(Space.m)) { LoadingIndicator(Modifier.size(Scale.InlineLoading)) }
            } else {
                IconAction(Icons.Filled.Share, stringResource(R.string.share), onShare)
            }
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val timeline = state.timeline
        val stats = state.stats
        val phase = when {
            state.loading -> DetailPhase.Loading
            state.error || timeline == null || stats == null -> DetailPhase.Error
            else -> DetailPhase.Ready
        }
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(phase, transitionSpec = { swap }, label = "sessionDetailPhase", contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) { shown ->
                when (shown) {
                    DetailPhase.Loading -> LoadingBox(label = stringResource(R.string.session_loading))
                    DetailPhase.Error -> ErrorState(stringResource(R.string.session_error), onRetry)
                    DetailPhase.Ready -> if (timeline != null && stats != null) Column(
                        Modifier
                            .widthIn(max = Scale.WidePageMaxWidth)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = PageMargin)
                            .padding(top = Space.s, bottom = Space.l + LocalLaunchCardHeight.current),
                        verticalArrangement = Arrangement.spacedBy(Space.l),
                    ) {
                        if (s?.exit?.reason in CRASH_EXITS) {
                            SecondaryButton(onClick = onCrash) { Text(stringResource(R.string.sessions_what_happened), maxLines = 1) }
                        }
                        if (state.noFrames) {
                            NoticeCard(
                                Icons.Filled.Insights,
                                stringResource(R.string.session_no_frames),
                                body = stringResource(R.string.session_no_frames_body),
                                tone = Tone.Info,
                            )
                        } else {
                            StatTiles(stats)
                            SessionGraph(timeline, stats)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatTiles(stats: SessionStats) {
    val tiles = buildList {
        add(stringResource(R.string.stat_low1) to stats.low1PctFps.roundToInt().toString())
        add(stringResource(R.string.stat_low01) to stats.low01PctFps.roundToInt().toString())
        add(stringResource(R.string.stat_stutters) to stats.stutterCount.toString())
        add(stringResource(R.string.stat_longest) to stringResource(R.string.stat_ms, stats.longestFrameMs.roundToInt()))
        add(stringResource(R.string.stat_throttled) to durationText(stats.throttledMs))
        stats.peakHeapBytes?.let { add(stringResource(R.string.stat_peak_heap) to megabytesText((it / 1_048_576).toInt())) }
        add(stringResource(R.string.stat_duration) to durationText(stats.durationMs))
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        BrickCard(tone = Tone.Accent) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(stats.avgFps.roundToInt().toString(), style = MaterialTheme.typography.displayLargeEmphasized)
                Text(
                    stringResource(R.string.stat_avg_fps),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Space.m, bottom = Space.s).weight(1f),
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cols = if (maxWidth >= 560.dp) 4 else 2
            val rows = tiles.chunked(cols)
            val outer = SegmentOuterCorner
            val inner = SegmentInnerCorner
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                rows.forEachIndexed { r, row ->
                    val isTop = r == 0
                    val isBottom = r == rows.lastIndex
                    Row(horizontalArrangement = Arrangement.spacedBy(SegmentGap), modifier = Modifier.fillMaxWidth()) {
                        row.forEachIndexed { c, (label, value) ->
                            val isStart = c == 0
                            val isEnd = c == row.lastIndex
                            val shape = RoundedCornerShape(
                                topStart = if (isTop && isStart) outer else inner,
                                topEnd = if (isTop && isEnd) outer else inner,
                                bottomStart = if (isBottom && isStart) outer else inner,
                                bottomEnd = if (isBottom && isEnd) outer else inner,
                            )
                            StatTile(label, value, shape, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatTile(label: String, value: String, shape: RoundedCornerShape, modifier: Modifier) {
    Surface(color = LauncherSurfaces.segment, contentColor = MaterialTheme.colorScheme.onSurface, shape = shape, modifier = modifier) {
        Column(Modifier.padding(Space.l)) {
            Text(value, style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun clockText(seconds: Float): String {
    val s = seconds.roundToInt()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun durationText(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val min = (safe / 60_000).toInt()
    return when {
        safe < 60_000 -> stringResource(R.string.dur_seconds, (safe / 1000).toInt())
        min < 60 -> stringResource(R.string.dur_minutes, min)
        else -> stringResource(R.string.dur_hours, min / 60, min % 60)
    }
}

@Composable
private fun whenText(epochMs: Long): String {
    val context = LocalContext.current
    return DateUtils.formatDateTime(context, epochMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
}
