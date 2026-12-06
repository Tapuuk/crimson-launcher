package com.phonelauncher.app.ui.content

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import com.phonelauncher.app.ui.components.VerdictMark
import com.phonelauncher.app.ui.motion.AppMotion
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import android.text.format.DateUtils
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.LauncherSwitch
import com.phonelauncher.app.ui.components.ProjectIcon
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.app.ui.components.focusRing

/** One row of a content list; [key] is the file name. */
@Immutable
data class ContentItem(
    val key: String,
    val name: String,
    val version: String?,
    val enabled: Boolean,
    val updateTo: String? = null,
    /** Only [Level.RISKY] and [Level.BROKEN] show; anything else is no warning. */
    val warning: Level? = null,
    val icon: ImageBitmap? = null,
    /** The store's project icon, shown when the file has no icon of its own. */
    val iconUrl: String? = null,
    val locked: Boolean = false,
    /** Where the file came from, when a store is known; Prism's Provider column. */
    val source: ModSource? = null,
    /** Prism's Last modified column. */
    val modifiedEpochMs: Long? = null,
    /** A controller mod, listed in its own section. */
    val controller: Boolean = false,
)

@Immutable
data class ContentListActions(
    val onToggle: (String, Boolean) -> Unit,
    val onOpen: (String) -> Unit,
    val onSelect: (String) -> Unit,
    val onWarning: (String) -> Unit = {},
    /** False while a change to the folder is running, so switches can't race it. */
    val canToggle: Boolean = true,
)

fun ContentKind.glyph(): ImageVector = when (this) {
    ContentKind.MODS -> Icons.Filled.Extension
    ContentKind.RESOURCE_PACKS -> Icons.Filled.Palette
    ContentKind.SHADER_PACKS -> Icons.Filled.WbSunny
    ContentKind.DATA_PACKS -> Icons.Filled.ViewInAr
}

/** The rows of a content list, as one segmented group. Long-press or tapping the icon selects. */
fun LazyListScope.contentRows(
    items: List<ContentItem>,
    kind: ContentKind,
    selected: Set<String>,
    actions: ContentListActions,
) {
    val selecting = selected.isNotEmpty()
    val sections = if (kind == ContentKind.MODS) items.byProblem({ it.controller }) { it.warning } else listOf(ProblemSection.OTHER to items)
    val titled = sections.size > 1 || sections.firstOrNull()?.first != ProblemSection.OTHER
    for ((section, rows) in sections) {
        if (titled) item(key = "problem-${section.name}", contentType = "header") {
            Box(with(AppMotion) { itemPlacement() }) { ProblemSectionHeader(section, rows.size, first = section == sections.first().first) }
        }
        itemsIndexed(rows, key = { _, it -> it.key }, contentType = { _, _ -> "content" }) { i, item ->
            ContentRow(item, kind, Seg(i, rows.size), selecting, item.key in selected, actions, with(AppMotion) { itemPlacement() })
        }
    }
}

@Composable
private fun ContentRow(
    item: ContentItem,
    kind: ContentKind,
    seg: Seg,
    selecting: Boolean,
    selected: Boolean,
    actions: ContentListActions,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(if (item.enabled) 1f else 0.38f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "contentAlpha")
    val switchLabel = stringResource(R.string.content_switch, item.name)
    val selectLabel = stringResource(R.string.content_select)
    val key = item.key
    val onSelect = remember(actions, key) { { actions.onSelect(key) } }
    val onToggle = remember(actions, key) { { checked: Boolean -> actions.onToggle(key, checked) } }
    val onClick = remember(selecting, actions, key) { { if (selecting) actions.onSelect(key) else actions.onOpen(key) } }
    val onWarning = remember(actions, key) { { actions.onWarning(key) } }
    SegmentedRow(
        seg = seg,
        headline = { Text(item.name, maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.alpha(alpha)) },
        supporting = supportingLine(item, alpha, onWarning),
        leading = { Leading(item, kind, selecting, selected, alpha, onSelect) },
        trailing = {
            LauncherSwitch(
                checked = item.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = switchLabel },
                enabled = actions.canToggle,
            )
        },
        onClick = onClick,
        onLongClick = onSelect,
        onLongClickLabel = selectLabel,
        modifier = modifier,
    )
}

private fun supportingLine(item: ContentItem, alpha: Float, onWarning: () -> Unit): (@Composable () -> Unit)? {
    val warning = item.warning?.takeIf { it == Level.RISKY || it == Level.BROKEN }
    val source = item.source?.takeIf { it != ModSource.LOCAL }
    if (item.version == null && item.updateTo == null && warning == null && !item.locked && source == null && item.modifiedEpochMs == null) return null
    return {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalArrangement = Arrangement.spacedBy(SegmentGap),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(alpha)) {
                val sourceLabel = source?.let { stringResource(if (it == ModSource.BROWSER) R.string.browser_dl_from_browser else R.string.source_modrinth) }
                val dateLabel = item.modifiedEpochMs?.let { shortDate(it) }
                val version = remember(item.version, item.updateTo, sourceLabel, dateLabel) {
                    if (item.updateTo != null) {
                        item.version
                    } else {
                        buildString {
                            item.version?.let { append(it) }
                            sourceLabel?.let {
                                if (isNotEmpty()) append(" · ")
                                append(it)
                            }
                            dateLabel?.let {
                                if (isNotEmpty()) append(" · ")
                                append(it)
                            }
                        }.takeIf { it.isNotEmpty() }
                    }
                }
                version?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
                item.updateTo?.let {
                    Text(
                        if (item.version != null) " → $it" else it,
                        color = LauncherColors.accentText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (item.locked) {
                    val label = stringResource(R.string.content_locked)
                    Icon(Icons.Filled.Lock, label, Modifier.padding(start = Space.xs).size(14.dp))
                }
            }
            if (warning != null) WarningChip(warning, onWarning)
        }
    }
}

@Composable
private fun shortDate(epochMs: Long): String {
    val context = LocalContext.current
    return remember(epochMs) { DateUtils.formatDateTime(context, epochMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH) }
}

/** The one verdict a list shows: Risky or Won't work. Opens the reasons. */
@Composable
fun WarningChip(level: Level, onClick: () -> Unit) {
    val label = stringResource(if (level == Level.BROKEN) R.string.content_wont_work else R.string.content_risky)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .focusRing(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.xs, vertical = SegmentGap),
    ) {
        VerdictMark(level)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun Leading(item: ContentItem, kind: ContentKind, selecting: Boolean, selected: Boolean, alpha: Float, onSelect: () -> Unit) {
    val corner by AppMotion.animateNonNegativeDpAsState(
        if (selected) 20.dp else 12.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "iconCorner",
    )
    val shape = remember(corner) { RoundedCornerShape(corner) }
    val glyph = remember(kind) { kind.glyph() }
    val label = stringResource(R.string.browse_select, item.name)
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .focusRing(CircleShape)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onSelect() })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = selecting,
            transitionSpec = { fadeIn(effects) togetherWith fadeOut(effects) },
            label = "leading",
        ) { choosing ->
            when {
                choosing -> Surface(
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = shape,
                    modifier = Modifier.size(Scale.RowIcon).then(
                        if (selected) Modifier else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, shape),
                    ),
                ) {
                    if (selected) Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, null, Modifier.size(22.dp)) }
                }
                item.icon != null -> Image(
                    item.icon,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(Scale.RowIcon).alpha(alpha).clip(shape),
                )
                item.iconUrl != null -> ProjectIcon(item.iconUrl, glyph, Modifier.alpha(alpha))
                else -> Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = shape,
                    modifier = Modifier.size(Scale.RowIcon).alpha(alpha),
                ) { Box(contentAlignment = Alignment.Center) { Icon(glyph, null, Modifier.size(22.dp)) } }
            }
        }
    }
}
