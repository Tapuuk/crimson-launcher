package com.phonelauncher.app.ui.instance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.motion.AppMotion
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.GroupGap
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.segmentShape
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.text.CodeText
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.app.ui.components.focusRing

class PhoneSafeActions(
    val onSwitch: (Boolean) -> Unit = {},
    val onUndo: (String) -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onDisable: (String) -> Unit = {},
    val onOpenChange: (Boolean) -> Unit = {},
)

/** Why a mod is disabled or suggested: the crash it caused, or the disabled mod it needs. */
@Composable
fun phoneSafeReason(e: PhoneSafeEntry, all: List<PhoneSafeEntry>): String {
    val res = LocalResources.current
    if (e.kind == PhoneSafeKind.UPDATED) {
        return when (e.cause) {
            PhoneSafeCause.NEEDS -> stringResource(R.string.phonesafe_updated_needs, all.firstOrNull { it.kind == PhoneSafeKind.UPDATED && it.key == e.needs }?.name ?: e.needs.orEmpty())
            else -> stringResource(R.string.phonesafe_updated_why)
        }
    }
    return when (e.cause) {
        PhoneSafeCause.CRASH -> CodeText.resolve(res, e.reasonCode.orEmpty(), e.reasonArgs, e.reasonText.orEmpty(), prefix = "", suffix = "_title")
        PhoneSafeCause.NEEDS -> {
            val needed = all.firstOrNull { it.kind == PhoneSafeKind.OFF && it.key == e.needs }
            stringResource(R.string.phonesafe_needs, needed?.name ?: e.needs.orEmpty())
        }
        PhoneSafeCause.UNOBTAINABLE -> stringResource(R.string.phonesafe_unobtainable, e.needs.orEmpty())
        null -> ""
    }
}

/** Name, reason, the log line that blamed it, and Undo for a disabled mod or Disable for a suggested one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OffMod(
    e: PhoneSafeEntry,
    all: List<PhoneSafeEntry>,
    busy: String?,
    actions: PhoneSafeActions,
    showName: Boolean,
    undoLabel: Int = R.string.undo,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (showName) Text(entryTitle(e), style = MaterialTheme.typography.titleSmall)
        Text(phoneSafeReason(e, all), style = MaterialTheme.typography.bodyMedium)
        e.line?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (busy == e.key) {
            LoadingIndicator(Modifier.size(Scale.RowIcon))
        } else {
            val suggested = e.kind == PhoneSafeKind.SUGGESTED
            SecondaryButton(
                text = stringResource(if (suggested) R.string.phonesafe_disable else undoLabel),
                onClick = { if (suggested) actions.onDisable(e.key) else actions.onUndo(e.key) },
                enabled = busy == null,
            )
        }
    }
}

/** The mods just disabled and the ones offered for disabling, shown above the tabs until the player taps OK. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhoneSafeNotice(entries: List<PhoneSafeEntry>, busy: String?, actions: PhoneSafeActions, modifier: Modifier = Modifier) {
    val hasContent = entries.any { (it.kind == PhoneSafeKind.OFF && !it.seen) || it.kind == PhoneSafeKind.SUGGESTED || it.kind == PhoneSafeKind.UPDATED }
    var lastEntries by remember { mutableStateOf(entries) }
    if (hasContent) lastEntries = entries
    val shownEntries = if (hasContent) entries else lastEntries
    val off = shownEntries.filter { it.kind == PhoneSafeKind.OFF && !it.seen }
    val suggested = shownEntries.filter { it.kind == PhoneSafeKind.SUGGESTED }.take(MAX_IN_NOTICE)
    val updated = shownEntries.filter { it.kind == PhoneSafeKind.UPDATED }
    if (off.isEmpty() && suggested.isEmpty() && updated.isEmpty()) return
    val shown = off.take(MAX_IN_NOTICE)
    BrickCard(modifier, tone = Tone.Warning) {
        if (updated.isNotEmpty()) {
            Text(
                pluralStringResource(R.plurals.phonesafe_updated_title, updated.size, updated.size),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.semantics { heading() },
            )
            for (e in updated) OffMod(e, shownEntries, busy, actions, showName = true)
        }
        if (off.isNotEmpty()) {
            Text(
                noticeTitle(off),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.semantics { heading() },
            )
            for (e in shown) OffMod(e, shownEntries, busy, actions, showName = true)
            if (off.size > shown.size) {
                val more = off.size - shown.size
                Text(pluralStringResource(R.plurals.phonesafe_more, more, more), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (suggested.isNotEmpty()) {
            Text(
                pluralStringResource(R.plurals.phonesafe_suggest_title, suggested.size),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.semantics { heading() },
            )
            for (e in suggested) OffMod(e, shownEntries, busy, actions, showName = true)
        }
        SecondaryButton(stringResource(R.string.ok), actions.onDismiss)
    }
}

/** The switch for turning off crashing mods, in the instance's Settings tab. */
fun LazyListScope.phoneSafeSettings(on: Boolean, busy: String?, actions: PhoneSafeActions) {
    item(key = "phonesafe-switch") {
        SegmentedSwitchRow(
            seg = Seg(0, 1),
            title = stringResource(R.string.phonesafe_title),
            body = stringResource(R.string.phonesafe_switch_body),
            checked = on,
            onCheckedChange = actions.onSwitch,
            enabled = busy == null,
            leading = { IconBadge(Icons.Filled.PhoneAndroid) },
            modifier = Modifier.padding(top = GroupGap),
        )
    }
}

/**
 * Always at the top of the Mods tab for a modded instance: what phone-safe mode turned off here and why, each with
 * Turn back on. Folded by default; the player's choice is kept per instance.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhoneSafeSection(
    entries: List<PhoneSafeEntry>,
    open: Boolean,
    busy: String?,
    actions: PhoneSafeActions,
    modifier: Modifier = Modifier,
) {
    val off = entries.filter { it.kind == PhoneSafeKind.OFF }
    var lastOff by remember { mutableStateOf(off) }
    if (off.isNotEmpty()) lastOff = off
    val shownOff = off.ifEmpty { lastOff }
    val rotation by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "phoneSafeChevron")
    val title = stringResource(R.string.phonesafe_section_title)
    val summary = if (shownOff.isEmpty()) stringResource(R.string.phonesafe_none) else pluralStringResource(R.plurals.phonesafe_section_count, shownOff.size, shownOff.size)
    val stateDesc = stringResource(if (open) R.string.settings_phone_expanded else R.string.settings_phone_collapsed)
    SegmentedBox(Seg(0, 1), modifier.padding(horizontal = PageMargin).padding(top = Space.s), contentPadding = PaddingValues(0.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { stateDescription = stateDesc }
                .focusRing(segmentShape(Seg(0, 1)))
                .toggleable(value = open, role = Role.Button, onValueChange = actions.onOpenChange)
                .padding(Space.l),
        ) {
            IconBadge(Icons.Filled.PowerSettingsNew)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.ExpandMore, null, Modifier.rotate(rotation))
        }
        AnimatedVisibility(open && shownOff.isNotEmpty(), enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            Column(Modifier.padding(start = Space.l, end = Space.l, bottom = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                for (e in shownOff) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(e.name ?: e.fileName.orEmpty(), style = MaterialTheme.typography.titleSmall)
                        OffMod(e, entries, busy, actions, showName = false, undoLabel = R.string.phonesafe_turn_back_on)
                    }
                }
            }
        }
    }
}

private const val MAX_IN_NOTICE = 3

@Composable
private fun entryTitle(e: PhoneSafeEntry): String {
    val name = e.name ?: e.fileName.orEmpty()
    if (e.kind != PhoneSafeKind.UPDATED) return name
    val from = e.reasonArgs["from"]
    val to = e.reasonArgs["to"]
    return if (from != null && to != null) stringResource(R.string.phonesafe_updated, name, from, to) else stringResource(R.string.phonesafe_updated_unversioned, name)
}

/** Counts the mods that stopped the game apart from the ones disabled only because they needed them. */
@Composable
private fun noticeTitle(off: List<PhoneSafeEntry>): String {
    val (needing, crashed) = off.partition { it.cause == PhoneSafeCause.NEEDS }
    return when {
        crashed.isNotEmpty() && crashed.all { it.cause == PhoneSafeCause.UNOBTAINABLE } ->
            pluralStringResource(R.plurals.phonesafe_unobtainable_title, off.size, off.size)
        needing.isEmpty() -> pluralStringResource(R.plurals.phonesafe_notice_title, off.size, off.size)
        crashed.isEmpty() -> pluralStringResource(R.plurals.phonesafe_disabled_count, off.size, off.size)
        crashed.size == 1 -> pluralStringResource(
            R.plurals.phonesafe_notice_title_one_needs, needing.size, crashed[0].name ?: crashed[0].key, needing.size,
        )
        else -> pluralStringResource(R.plurals.phonesafe_notice_title_needs, needing.size, crashed.size, needing.size)
    }
}
