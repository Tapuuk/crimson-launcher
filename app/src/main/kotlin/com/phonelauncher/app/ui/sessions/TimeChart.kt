package com.phonelauncher.app.ui.sessions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.components.Space

@Composable
fun markerColor(kind: MarkerKind): Color = when (kind) {
    MarkerKind.FIRST_FRAME -> MaterialTheme.colorScheme.primary
    MarkerKind.LOW_MEMORY -> MaterialTheme.colorScheme.tertiary
    MarkerKind.THERMAL -> MaterialTheme.colorScheme.error
    MarkerKind.BACKGROUND -> MaterialTheme.colorScheme.outline
    MarkerKind.FIX -> MaterialTheme.colorScheme.secondary
}

/** One lane of the session graph; every lane maps x the same way, [fromS]..[toS] across the width. */
@Composable
fun TimeChart(
    title: String,
    value: String?,
    series: Series,
    fromS: Double,
    toS: Double,
    yMax: Float,
    color: Color,
    markers: List<Marker>,
    description: String,
    modifier: Modifier = Modifier,
    refLines: List<Float> = emptyList(),
    stepped: Boolean = false,
    height: Dp = 96.dp,
    spikes: Series? = null,
    secondary: Series? = null,
    scrubS: Double? = null,
    yTopLabel: String? = null,
) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val scrubColor = MaterialTheme.colorScheme.onSurface
    val markerColors = MarkerKind.entries.associateWith { markerColor(it) }
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f)) }
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth().padding(bottom = Space.xs)) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            if (value != null) Text(value, style = MaterialTheme.typography.labelLarge, color = color)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                .clip(MaterialTheme.shapes.medium),
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = description },
            ) {
                val top = yMax.coerceAtLeast(0.0001f)
                val span = (toS - fromS).coerceAtLeast(1e-6)
                fun x(s: Float) = ((s - fromS) / span * size.width).toFloat()
                fun y(v: Float) = size.height - (v / top).coerceIn(0f, 1f) * size.height
                refLines.forEach { r ->
                    drawLine(grid, Offset(0f, y(r)), Offset(size.width, y(r)), strokeWidth = 1.dp.toPx(), pathEffect = dash)
                }
                markers.forEach { m ->
                    if (m.xS < fromS || m.xS > toS) return@forEach
                    drawLine(markerColors.getValue(m.kind).copy(alpha = 0.55f), Offset(x(m.xS), 0f), Offset(x(m.xS), size.height), strokeWidth = 1.5.dp.toPx())
                }
                if (spikes != null) {
                    for (i in 0 until minOf(spikes.size, series.size)) {
                        val hi = spikes.ys[i]
                        val lo = series.ys[i]
                        if (hi.isNaN() || lo.isNaN() || hi < lo * 1.5f) continue
                        drawLine(color.copy(alpha = 0.5f), Offset(x(spikes.xs[i]), y(lo)), Offset(x(spikes.xs[i]), y(hi)), strokeWidth = 1.5.dp.toPx())
                    }
                }
                if (secondary != null) {
                    drawPath(linePath(secondary, ::x, ::y, stepped), color.copy(alpha = 0.55f), style = Stroke(width = 1.dp.toPx()))
                }
                val fill = fillPath(series, ::x, ::y, stepped, size.height)
                drawPath(fill, color.copy(alpha = 0.18f))
                drawPath(linePath(series, ::x, ::y, stepped), color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                if (scrubS != null && scrubS in fromS..toS) {
                    val sx = x(scrubS.toFloat())
                    drawLine(scrubColor, Offset(sx, 0f), Offset(sx, size.height), strokeWidth = 1.5.dp.toPx())
                }
            }
            if (yTopLabel != null) {
                Text(
                    yTopLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.8f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
    }
}

private inline fun forEachRun(s: Series, block: (i: Int, startsRun: Boolean) -> Unit) {
    var open = false
    for (i in 0 until s.size) {
        if (s.ys[i].isNaN()) {
            open = false
            continue
        }
        block(i, !open)
        open = true
    }
}

private fun linePath(s: Series, x: (Float) -> Float, y: (Float) -> Float, stepped: Boolean): Path {
    val p = Path()
    var lastY = 0f
    forEachRun(s) { i, starts ->
        val px = x(s.xs[i])
        val py = y(s.ys[i])
        if (starts) {
            p.moveTo(px, py)
        } else {
            if (stepped) p.lineTo(px, lastY)
            p.lineTo(px, py)
        }
        lastY = py
    }
    return p
}

private fun fillPath(s: Series, x: (Float) -> Float, y: (Float) -> Float, stepped: Boolean, bottom: Float): Path {
    val p = Path()
    var open = false
    var startX = 0f
    var lastX = 0f
    var lastY = 0f
    fun close() {
        if (!open) return
        p.lineTo(lastX, bottom)
        p.lineTo(startX, bottom)
        p.close()
    }
    forEachRun(s) { i, starts ->
        val px = x(s.xs[i])
        val py = y(s.ys[i])
        if (starts) {
            close()
            p.moveTo(px, bottom)
            p.lineTo(px, py)
            startX = px
            open = true
        } else {
            if (stepped) p.lineTo(px, lastY)
            p.lineTo(px, py)
        }
        lastX = px
        lastY = py
    }
    close()
    return p
}

@Composable
fun MarkerLegend(kinds: Set<MarkerKind>, label: @Composable (MarkerKind) -> String, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        MarkerKind.entries.filter { it in kinds }.forEach { k ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = Space.xs)) {
                Spacer(Modifier.size(10.dp).background(markerColor(k), CircleShape))
                Spacer(Modifier.size(Space.s))
                Text(label(k), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
