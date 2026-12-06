package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.motion.rememberHaptics
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** Where a row sits in a group of joined rows: the first and last get the big outer corners. */
@Immutable
data class Seg(val index: Int, val count: Int) {
    companion object {
        val Single = Seg(0, 1)
    }
}

/** Gap between joined rows of one group. */
val SegmentGap: Dp = ListItemDefaults.SegmentedGap

/** Side margin of grouped pages. */
val PageMargin: Dp = 16.dp

/** Gap before a new group inside a list spaced by [SegmentGap], yielding 16 dp total separation. */
val GroupGap: Dp = Space.l - SegmentGap

/** Pixel Settings row height; one-line rows get the same height so groups read evenly. */
val RowMinHeight: Dp = 72.dp

/** Outer corner radius of a segmented group or tiled block: 20 dp. */
val SegmentOuterCorner: Dp = 20.dp

/** Inner corner radius between joined rows or tiles: 4 dp. */
val SegmentInnerCorner: Dp = 4.dp

/** Pixel Settings corners: 20 dp on the group's outer edge, 4 dp between rows, 28 dp when selected. */
@Composable
fun segmentShapes(seg: Seg): ListItemShapes {
    val top = if (seg.index == 0) SegmentOuterCorner else SegmentInnerCorner
    val bottom = if (seg.index == seg.count - 1) SegmentOuterCorner else SegmentInnerCorner
    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    return ListItemDefaults.shapes(
        shape = shape,
        selectedShape = RoundedCornerShape(28.dp),
        pressedShape = RoundedCornerShape(SegmentOuterCorner),
        focusedShape = shape,
        hoveredShape = shape,
        draggedShape = RoundedCornerShape(SegmentOuterCorner),
    )
}

@Composable
fun segmentShape(seg: Seg): Shape = segmentShapes(seg).shape

@Composable
fun segmentColors(): ListItemColors = ListItemDefaults.segmentedColors(
    containerColor = LauncherSurfaces.segment,
    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
)

/** Section title above a group, flush with the group's edge and 16 dp below the previous group. */
@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier, first: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = LauncherColors.accentText,
        modifier = modifier
            .padding(top = if (first) Space.s else GroupGap, bottom = Space.s)
            .semantics { heading() },
    )
}

/** A plain or clickable row of a group. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SegmentedRow(
    seg: Seg,
    headline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supporting: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    enabled: Boolean = true,
    colors: ListItemColors = segmentColors(),
) {
    val m = modifier.fillMaxWidth().heightIn(min = RowMinHeight)
    if (onClick == null && onLongClick == null) {
        SegmentedListItem(
            shapes = segmentShapes(seg),
            modifier = m,
            enabled = enabled,
            leadingContent = leading,
            trailingContent = trailing,
            supportingContent = supporting,
            colors = colors,
            content = headline,
        )
    } else {
        val haptics = rememberHaptics()
        SegmentedListItem(
            onClick = onClick ?: {},
            shapes = segmentShapes(seg),
            modifier = m.focusRing(segmentShape(seg)),
            enabled = enabled,
            leadingContent = leading,
            trailingContent = trailing,
            supportingContent = supporting,
            onLongClick = onLongClick?.let { long -> { haptics.longPress(); long() } },
            onLongClickLabel = onLongClickLabel,
            colors = colors,
            content = headline,
        )
    }
}

@Composable
fun SegmentedRow(
    seg: Seg,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
) = SegmentedRow(
    seg = seg,
    headline = { Text(title) },
    modifier = modifier,
    supporting = body?.let { { Text(it) } },
    leading = leading,
    trailing = trailing,
    onClick = onClick,
    enabled = enabled,
)

/** A row whose whole surface flips a switch, with a check in the thumb when on. [onInfo] adds an info button before the switch. */
@Composable
fun SegmentedSwitchRow(
    seg: Seg,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onInfo: (() -> Unit)? = null,
) = ToggleRow(seg, checked, onCheckedChange, { Text(title) }, modifier, body?.let { { Text(it) } }, leading, enabled) {
    if (onInfo == null) {
        LauncherSwitch(checked, onCheckedChange = null, enabled = enabled)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            InfoButton(onInfo)
            LauncherSwitch(checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

/** A row whose whole surface ticks a checkbox at its end, for picking several items of a list. */
@Composable
fun SegmentedCheckRow(
    seg: Seg,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    headline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supporting: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) = ToggleRow(seg, checked, onCheckedChange, headline, modifier, supporting, leading, enabled) {
    Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ToggleRow(
    seg: Seg,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    headline: @Composable () -> Unit,
    modifier: Modifier,
    supporting: (@Composable () -> Unit)?,
    leading: (@Composable () -> Unit)?,
    enabled: Boolean,
    control: @Composable () -> Unit,
) {
    val haptics = rememberHaptics()
    val shapes = segmentShapes(seg)
    val base = segmentColors()
    SegmentedListItem(
        checked = checked,
        onCheckedChange = {
            haptics.toggle(it)
            onCheckedChange(it)
        },
        shapes = shapes.copy(selectedShape = shapes.shape),
        modifier = modifier.focusRing(shapes.shape).fillMaxWidth().heightIn(min = RowMinHeight),
        enabled = enabled,
        leadingContent = leading,
        trailingContent = control,
        supportingContent = supporting,
        colors = ListItemDefaults.segmentedColors(
            containerColor = base.containerColor,
            selectedContainerColor = base.containerColor,
            selectedContentColor = base.contentColor,
            selectedLeadingContentColor = base.leadingContentColor,
            selectedTrailingContentColor = base.trailingContentColor,
            selectedSupportingContentColor = base.supportingContentColor,
        ),
        content = headline,
    )
}

/** One choice of a list where a single row is picked: the picked row turns tonal, rounds and shows a check. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SegmentedPickRow(
    seg: Seg,
    selected: Boolean,
    onClick: () -> Unit,
    headline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supporting: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    selectedLabel: String? = null,
    enabled: Boolean = true,
) {
    val haptics = rememberHaptics()
    SegmentedListItem(
        selected = selected,
        onClick = {
            if (!selected) haptics.tick()
            onClick()
        },
        shapes = segmentShapes(seg),
        colors = segmentColors(),
        enabled = enabled,
        leadingContent = leading,
        supportingContent = supporting,
        trailingContent = if (selected) {
            { Icon(Icons.Filled.CheckCircle, selectedLabel, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        } else {
            null
        },
        modifier = modifier.focusRing(segmentShapes(seg).let { if (selected) it.selectedShape else it.shape }).fillMaxWidth().heightIn(min = RowMinHeight),
        content = headline,
    )
}

/**
 * The switch used everywhere, like the system Settings switch: a check in the thumb when on, a cross when off.
 * The check takes the primary color on the onPrimary thumb, the pair M3 keeps apart in every scheme.
 */
@Composable
fun LauncherSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val haptics = rememberHaptics()
    val c = MaterialTheme.colorScheme
    RingedControl(CircleShape, if (onCheckedChange != null) modifier else Modifier) { m ->
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { change -> { on: Boolean -> haptics.toggle(on); change(on) } },
        enabled = enabled,
        thumbContent = {
            Icon(if (checked) Icons.Filled.Check else Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize))
        },
        colors = SwitchDefaults.colors(
            checkedThumbColor = c.onPrimary,
            checkedTrackColor = c.primary,
            checkedIconColor = c.primary,
            uncheckedThumbColor = c.outline,
            uncheckedTrackColor = c.surfaceContainerHighest,
            uncheckedBorderColor = c.outline,
            uncheckedIconColor = c.surfaceContainerHighest,
        ),
        modifier = if (onCheckedChange != null) m else modifier,
    )
    }
}

/** A group segment holding custom content, such as a slider or a button group. */
@Composable
fun SegmentedBox(
    seg: Seg,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(Space.l),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(color = LauncherSurfaces.segment, shape = segmentShape(seg), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(contentPadding), content = content)
    }
}

/** One row of a [group]; its content gets the row's place in the group. */
class GroupRow(val key: String, val content: @Composable (Seg) -> Unit)

/** Adds a header and joined rows to a lazy list whose items are spaced by [SegmentGap]. */
/** The keys [content] gives its items, in order, without composing any of them. */
fun itemKeys(content: LazyListScope.() -> Unit): List<Any?> = buildList {
    object : LazyListScope {
        override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
            add(key)
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { add(key?.invoke(it)) }
        }

        override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(Int) -> Unit) {
            add(key)
        }
    }.content()
}

fun LazyListScope.group(key: String, header: (@Composable () -> String)?, rows: List<GroupRow>, first: Boolean = false) {
    if (header != null) item(key = "$key-header", contentType = "header") {
        Box(with(AppMotion) { itemPlacement() }) { GroupHeader(header(), first = first) }
    }
    rows.forEachIndexed { i, row ->
        item(key = "$key-${row.key}", contentType = "segment") { Box(with(AppMotion) { itemPlacement() }) { row.content(Seg(i, rows.size)) } }
    }
}
