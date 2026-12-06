package com.phonelauncher.app.ui.home

import com.phonelauncher.app.ui.components.GamepadKeys
import com.phonelauncher.app.ui.components.PadKeyboardField
import com.phonelauncher.app.ui.components.searchFieldFocus
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.rememberTypedText
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.HomeSort
import com.phonelauncher.app.ui.components.focusRing

class HomeFilterActions(
    val onQuery: (String) -> Unit = {},
    val onSort: (HomeSort) -> Unit = {},
    val onGroup: (GroupFilter) -> Unit = {},
    /** Collapses or opens a group header, "" for the ungrouped instances. */
    val onToggleGroup: (String) -> Unit = {},
    /** Moves an instance to a group, null for none; Home's menu leaves out Change group without it. */
    val onSetGroup: ((String, String?) -> Unit)? = null,
)

/** Browse's search bar, without the full-screen results: Home filters its own grid as you type. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val typed = rememberTypedText(query)
    val type = { text: String -> typed.type(text); onQuery(text) }
    Surface(shape = SearchBarDefaults.inputFieldShape, color = LauncherSurfaces.segment, modifier = modifier.fillMaxWidth()) {
        PadKeyboardField {
            SearchBarDefaults.InputField(
                query = typed.text,
                onQueryChange = type,
                onSearch = { if (GamepadKeys.padActive) focus.moveFocus(FocusDirection.Down) else focus.clearFocus() },
                expanded = false,
                onExpandedChange = {},
                placeholder = { Text(stringResource(R.string.home_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (typed.text.isNotEmpty()) InlineIcon(Icons.Filled.Clear, stringResource(R.string.content_clear_search), { type("") })
                },
                modifier = Modifier.fillMaxWidth().then(searchFieldFocus()),
            )
        }
    }
}

/** The sort chip, then one chip per group when there are groups. */
@Composable
fun HomeFilterRow(
    sort: HomeSort,
    groups: List<String>,
    hasUngrouped: Boolean,
    group: GroupFilter,
    actions: HomeFilterActions,
    modifier: Modifier = Modifier,
) {
    val chips = remember(groups, hasUngrouped) {
        buildList {
            if (groups.isNotEmpty()) {
                add(GroupFilter.All)
                groups.forEach { add(GroupFilter.Named(it)) }
                if (hasUngrouped) add(GroupFilter.Ungrouped)
            }
        }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = modifier.fillMaxWidth()) {
        item(key = "sort") { SortChip(sort, actions.onSort) }
        items(chips, key = { it.toString() }) { chip ->
            val on = chip == group
            BrickChip(
                label = groupLabel(chip),
                selected = on,
                onClick = { actions.onGroup(chip) },
                modifier = Modifier.padding(vertical = Space.s),
            )
        }
    }
}

@Composable
private fun SortChip(sort: HomeSort, onSort: (HomeSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        BrickChip(
            label = sortLabel(sort),
            selected = sort != AppSettings().homeSort,
            onClick = { open = true },
            icon = Icons.AutoMirrored.Filled.Sort,
            iconLabel = stringResource(R.string.home_sort),
            trailingIcon = Icons.Filled.ArrowDropDown,
            modifier = Modifier.padding(vertical = Space.s),
        )
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = HomeSort.entries.map { s -> MenuEntry(sortLabel(s), selected = s == sort) { open = false; onSort(s) } },
        )
    }
}

@Composable
private fun sortLabel(sort: HomeSort): String = stringResource(
    when (sort) {
        HomeSort.LAST_PLAYED -> R.string.home_sort_played
        HomeSort.NAME -> R.string.home_sort_name
        HomeSort.CREATED -> R.string.home_sort_created
        HomeSort.PLAY_TIME -> R.string.home_sort_time
    },
)

/** Prism's collapsible group header: the chevron, the group's name and how many instances it holds. */
@Composable
fun HomeGroupHeader(name: String, count: Int, collapsed: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val state = stringResource(if (collapsed) R.string.home_group_collapsed else R.string.home_group_expanded)
    val turn by animateFloatAsState(if (collapsed) -90f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "group chevron")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Scale.TouchTarget)
            .clip(CircleShape)
            .focusRing(CircleShape)
            .clickable(
                onClickLabel = stringResource(if (collapsed) R.string.home_group_expand else R.string.home_group_collapse),
                role = Role.Button,
                onClick = onToggle,
            )
            .semantics(mergeDescendants = true) {
                stateDescription = state
                heading()
            }
            .padding(horizontal = Space.s),
    ) {
        Icon(Icons.Filled.ExpandMore, null, Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.s))
        Text(
            name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(Space.s))
        Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun groupLabel(filter: GroupFilter): String = when (filter) {
    GroupFilter.All -> stringResource(R.string.home_group_all)
    GroupFilter.Ungrouped -> stringResource(R.string.home_group_none)
    is GroupFilter.Named -> filter.name
}

/** Prism's Change group: an existing group, no group, or a new one typed in. [onPick] gets null for no group. */
@Composable
fun ChangeGroupDialog(
    current: String?,
    groups: List<String>,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.group_change),
) {
    var picked by rememberSaveable { mutableStateOf(current.orEmpty()) }
    var typed by rememberSaveable { mutableStateOf("") }
    BrickDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = {
            val options = listOf("" to stringResource(R.string.group_none)) + groups.map { it to it }
            val active = if (typed.isBlank()) picked else "\u0000"
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                // "" is no group; a typed name unselects every row.
                Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                    options.forEachIndexed { i, (value, label) ->
                        SegmentedPickRow(
                            seg = Seg(i, options.size),
                            selected = value == active,
                            headline = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = {
                                picked = value
                                typed = ""
                            },
                        )
                    }
                }
                BrickField(
                    value = typed,
                    onValueChange = { typed = it.take(GROUP_NAME_MAX) },
                    label = stringResource(R.string.group_new),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.save), { onPick(typed.ifBlank { picked }.ifBlank { null }) }) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}
