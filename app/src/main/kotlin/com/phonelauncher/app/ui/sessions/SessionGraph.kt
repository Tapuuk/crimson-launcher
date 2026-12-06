package com.phonelauncher.app.ui.sessions

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.focusRing
import com.phonelauncher.app.ui.text.megabytesText
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** The visible part of the shared time axis, in seconds from the session start. */
@Stable
class Viewport(val durationS: Double) {
    var fromS by mutableDoubleStateOf(0.0)
        private set
    var toS by mutableDoubleStateOf(durationS)
        private set

    val spanS: Double get() = toS - fromS
    val zoomed: Boolean get() = spanS < durationS * 0.999

    fun timeAt(fraction: Float): Double = fromS + fraction * spanS

    /** Zooms by [zoom] around [anchor] (0..1 of the width), then moves by [pan] widths; positive pan shows earlier time. */
    fun transform(anchor: Float, zoom: Float, pan: Float) {
        if (!anchor.isFinite() || !zoom.isFinite() || zoom <= 0f || !pan.isFinite()) return
        val a = timeAt(anchor)
        val span = (spanS / zoom).coerceIn(min(ChartData.MIN_SPAN_S, durationS), durationS)
        set(a - anchor * span - pan * span, span)
    }

    fun set(from: Double, span: Double) {
        val s = span.coerceIn(min(ChartData.MIN_SPAN_S, durationS), durationS)
        val f = from.coerceIn(0.0, durationS - s)
        fromS = f
        toS = f + s
    }

    fun reset() = set(0.0, durationS)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SessionGraph(timeline: SessionTimeline, stats: SessionStats) {
    val viewport = remember(timeline) { Viewport(timeline.durationS) }
    var scrubS by rememberSaveable(timeline) { mutableStateOf<Double?>(null) }
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val buckets = if (widthPx == 0) 0 else (widthPx / with(density) { 2.dp.toPx() }).toInt().coerceIn(32, 800)
    var lanes by remember(timeline) { mutableStateOf<LaneData?>(null) }
    LaunchedEffect(timeline, buckets) {
        if (buckets == 0) return@LaunchedEffect
        snapshotFlow { viewport.fromS to viewport.toS }.conflate().collect { (from, to) ->
            lanes = withContext(Dispatchers.Default) { timeline.lanes(from, to, buckets) }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.session_graph),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = LauncherColors.accentText,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (viewport.zoomed) {
            IconAction(Icons.Filled.ZoomOutMap, stringResource(R.string.session_zoom_reset), viewport::reset)
        }
    }
    Text(stringResource(R.string.session_graph_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    scrubS?.let { t -> ReadoutCard(remember(timeline, t) { timeline.readout(t) }, onClose = { scrubS = null }) }

    val currentScrub by rememberUpdatedState(scrubS)
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.m),
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { widthPx = it.width }
            .testTag(GRAPH_TAG)
            .timelineGestures(viewport, onScrub = { fraction -> scrubS = viewport.timeAt(fraction).coerceIn(0.0, viewport.durationS) })
            .onKeyEvent { e ->
                val by = when (e.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) {
                    val step = viewport.spanS / SCRUB_STEPS
                    val from = scrubS?.coerceIn(viewport.fromS, viewport.toS) ?: ((viewport.fromS + viewport.toS) / 2 - by * step)
                    scrubS = (from + by * step).coerceIn(0.0, viewport.durationS)
                }
                true
            }
            .focusRing(MaterialTheme.shapes.medium)
            .focusable(),
    ) {
        lanes?.let { Lanes(timeline, it, viewport, stats, currentScrub) }
    }
    AxisLabels(viewport)
    MarkerLegend(timeline.markers.map { it.kind }.toSet(), label = { markerLabel(it) })
}

const val GRAPH_TAG = "session_graph"

private const val SCRUB_STEPS = 50

@Composable
private fun Lanes(timeline: SessionTimeline, lanes: LaneData, viewport: Viewport, stats: SessionStats, scrubS: Double?) {
    val from = viewport.fromS
    val to = viewport.toS
    val avgPeak = lanes.frames.avgMs.maxY()
    val worstPeak = lanes.frames.worstMs.maxY()
    val frameTop = niceFrameTop(maxOf(50f, minOf(worstPeak * 1.15f, maxOf(250f, avgPeak * 4f))))
    TimeChart(
        title = stringResource(R.string.chart_frame_time),
        value = stringResource(R.string.stat_ms, stats.medianFrameMs.roundToInt()),
        series = lanes.frames.avgMs,
        fromS = from,
        toS = to,
        yMax = frameTop,
        color = MaterialTheme.colorScheme.primary,
        markers = timeline.markers,
        description = stringResource(R.string.chart_frame_time_desc, stats.stutterCount),
        refLines = listOf(16.7f, 33.3f),
        height = 128.dp,
        spikes = lanes.frames.worstMs,
        scrubS = scrubS,
        yTopLabel = stringResource(R.string.stat_ms, frameTop.roundToInt()),
    )
    lanes.heapMb?.let { h ->
        val max = timeline.heapMaxMb
        val heapTop = maxOf(max ?: h.maxY(), 1f) * 1.12f
        TimeChart(
            title = stringResource(R.string.chart_heap),
            value = max?.let { stringResource(R.string.chart_heap_max, megabytesText(it.roundToInt())) },
            series = h,
            fromS = from,
            toS = to,
            yMax = heapTop,
            color = MaterialTheme.colorScheme.tertiary,
            markers = timeline.markers,
            description = stringResource(R.string.chart_heap),
            refLines = listOfNotNull(max),
            scrubS = scrubS,
            yTopLabel = megabytesText(heapTop.roundToInt()),
        )
    }
    lanes.thermal?.let { t ->
        TimeChart(
            title = stringResource(R.string.chart_thermal),
            value = null,
            series = t,
            fromS = from,
            toS = to,
            yMax = 4f,
            color = MaterialTheme.colorScheme.error,
            markers = timeline.markers,
            description = stringResource(R.string.chart_thermal),
            refLines = listOf(2f),
            stepped = true,
            height = 64.dp,
            scrubS = scrubS,
        )
    }
    lanes.cpuMaxMhz?.let { f ->
        val cpuTop = maxOf(timeline.cpuTopMhz, 1f) * 1.12f
        TimeChart(
            title = stringResource(R.string.chart_cpu),
            value = stringResource(R.string.stat_mhz, timeline.cpuTopMhz.roundToInt()),
            series = f,
            fromS = from,
            toS = to,
            yMax = cpuTop,
            color = MaterialTheme.colorScheme.secondary,
            markers = timeline.markers,
            description = stringResource(R.string.chart_cpu),
            secondary = lanes.cpuAvgMhz,
            scrubS = scrubS,
            yTopLabel = stringResource(R.string.stat_mhz, cpuTop.roundToInt()),
        )
    }
}

private fun niceFrameTop(value: Float): Float {
    val step = when {
        value <= 100f -> 25f
        value <= 300f -> 50f
        else -> 100f
    }
    return ceil(value / step) * step
}

@Composable
private fun AxisLabels(viewport: Viewport) {
    val precise = viewport.spanS < 60
    Row {
        listOf(viewport.fromS, viewport.fromS + viewport.spanS / 2, viewport.toS).forEachIndexed { i, t ->
            if (i > 0) Spacer(Modifier.weight(1f))
            Text(clockText(t, precise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadoutCard(r: Readout, onClose: () -> Unit) {
    BrickCard(Modifier.testTag(READOUT_TAG), contentPadding = 0.dp) {
        Column(Modifier.padding(start = Space.l, top = Space.xs, bottom = Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.readout_at, clockText(r.tS, precise = true)), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconAction(Icons.Filled.Close, stringResource(R.string.readout_close), onClose, place = IconPlace.Segment)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(end = Space.l)) {
                ReadoutItem(stringResource(R.string.readout_frame), r.frameMs?.let { stringResource(R.string.stat_ms_precise, it) })
                if (r.heapMb != null) {
                    val used = megabytesText(r.heapMb.roundToInt())
                    ReadoutItem(stringResource(R.string.chart_heap), r.heapMaxMb?.let { stringResource(R.string.readout_of, used, megabytesText(it.roundToInt())) } ?: used)
                }
                r.thermal?.let { ReadoutItem(stringResource(R.string.chart_thermal), thermalLabel(it)) }
                r.cpuMaxMhz?.let { max ->
                    val avg = r.cpuAvgMhz
                    ReadoutItem(
                        stringResource(R.string.readout_cpu),
                        if (avg == null) stringResource(R.string.stat_mhz, max.roundToInt())
                        else stringResource(R.string.readout_cpu_value, max.roundToInt(), avg.roundToInt()),
                    )
                }
                r.nearestEvent?.let { e ->
                    ReadoutItem(stringResource(R.string.readout_event), stringResource(R.string.readout_event_value, eventLabel(e.event), clockText(e.xS.toDouble(), precise = false)))
                }
            }
        }
    }
}

const val READOUT_TAG = "session_readout"

@Composable
private fun ReadoutItem(label: String, value: String?) {
    Column(Modifier.widthIn(min = 72.dp)) {
        Text(value ?: stringResource(R.string.readout_none), style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun thermalLabel(status: Int): String = stringResource(
    when {
        status <= 0 -> R.string.thermal_none
        status == 1 -> R.string.thermal_light
        status == 2 -> R.string.thermal_moderate
        status == 3 -> R.string.thermal_severe
        else -> R.string.thermal_critical
    },
)

@Composable
private fun eventLabel(e: SessionEvent): String = when (e) {
    is SessionEvent.RendererInit -> stringResource(R.string.event_renderer)
    is SessionEvent.FirstFrame -> stringResource(R.string.marker_first_frame)
    is SessionEvent.TrimMemory -> stringResource(R.string.event_trim)
    is SessionEvent.LowMemory -> stringResource(R.string.marker_low_memory)
    is SessionEvent.ThermalStatus -> stringResource(R.string.event_heat, thermalLabel(e.status))
    is SessionEvent.AppBackground -> stringResource(R.string.marker_background)
    is SessionEvent.AppForeground -> stringResource(R.string.event_foreground)
    is SessionEvent.FixApplied -> stringResource(R.string.marker_fix)
    is SessionEvent.Note -> e.message
}

@Composable
fun markerLabel(k: MarkerKind): String = stringResource(
    when (k) {
        MarkerKind.FIRST_FRAME -> R.string.marker_first_frame
        MarkerKind.LOW_MEMORY -> R.string.marker_low_memory
        MarkerKind.THERMAL -> R.string.marker_hot
        MarkerKind.BACKGROUND -> R.string.marker_background
        MarkerKind.FIX -> R.string.marker_fix
    },
)

private enum class GestureMode { UNDECIDED, PAN, ZOOM, SCRUB }

/**
 * One finger dragging sideways pans, two fingers pinch-zoom, a tap or a long press then drag scrubs.
 * A mostly vertical drag is left alone so the page still scrolls.
 */
private fun Modifier.timelineGestures(viewport: Viewport, onScrub: (Float) -> Unit): Modifier = pointerInput(viewport) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val width = size.width.toFloat().coerceAtLeast(1f)
        val slop = viewConfiguration.touchSlop
        var mode = GestureMode.UNDECIDED
        var dx = 0f
        var dy = 0f
        val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val ev = awaitPointerEvent()
                if (ev.changes.count { it.pressed } >= 2) {
                    mode = GestureMode.ZOOM
                    return@withTimeoutOrNull true
                }
                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (!c.pressed) {
                    c.consume()
                    onScrub(c.position.x / width)
                    return@withTimeoutOrNull false
                }
                dx += c.positionChange().x
                dy += c.positionChange().y
                if (abs(dx) > slop && abs(dx) > abs(dy)) {
                    mode = GestureMode.PAN
                    c.consume()
                    return@withTimeoutOrNull true
                }
                if (abs(dy) > slop) return@withTimeoutOrNull false
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }
        when (decided) {
            false -> return@awaitEachGesture
            null -> {
                mode = GestureMode.SCRUB
                onScrub(down.position.x / width)
            }
            else -> Unit
        }
        while (true) {
            val ev = awaitPointerEvent()
            val pressed = ev.changes.filter(PointerInputChange::pressed)
            if (pressed.isEmpty()) break
            if (mode == GestureMode.PAN && pressed.size >= 2) mode = GestureMode.ZOOM
            when (mode) {
                GestureMode.ZOOM -> {
                    if (pressed.size >= 2) {
                        val centroid = ev.calculateCentroid(useCurrent = true)
                        if (centroid.x.isFinite()) {
                            viewport.transform((centroid.x / width).coerceIn(0f, 1f), ev.calculateZoom(), ev.calculatePan().x / width)
                        }
                    }
                }
                GestureMode.PAN -> {
                    val c = pressed.first()
                    viewport.transform(0f, 1f, c.positionChange().x / width)
                }
                GestureMode.SCRUB -> onScrub((pressed.first().position.x / width).coerceIn(0f, 1f))
                GestureMode.UNDECIDED -> Unit
            }
            ev.changes.forEach { it.consume() }
        }
    }
}

fun clockText(seconds: Double, precise: Boolean): String {
    if (!precise) return clockText(seconds.toFloat())
    val tenths = (seconds * 10).roundToInt()
    val s = tenths / 10
    val frac = tenths % 10
    return if (s >= 3600) "%d:%02d:%02d.%d".format(s / 3600, s / 60 % 60, s % 60, frac) else "%d:%02d.%d".format(s / 60, s % 60, frac)
}
