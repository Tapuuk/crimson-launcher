package com.phonelauncher.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.IconToggle
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.RowButton
import com.phonelauncher.app.ui.components.MainFab
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.TaskProgress
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode

/**
 * Every brick on one page, for looking at the palette.
 * `adb shell am start -n com.phonelauncher.p/com.phonelauncher.app.debug.BricksActivity [--es theme light|dark] [--ei section N]`
 */
class BricksActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val theme = intent.getStringExtra("theme")?.let { t -> ThemeMode.entries.firstOrNull { it.name.equals(t, ignoreCase = true) } } ?: ThemeMode.SYSTEM
        val section = intent.getIntExtra("section", 0)
        setContent { LauncherTheme(themeMode = theme) { BricksPage(section) } }
    }
}

// Stacked cards sit Space.s apart; the list itself only spaces joined rows by SegmentGap.
private val CardGap = Modifier.padding(vertical = (Space.s - SegmentGap) / 2)

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.s))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BricksPage(section: Int) {
    var wrap by remember { mutableStateOf(true) }
    var grid by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(true) }
    var chip by remember { mutableStateOf(1) }
    var choice by remember { mutableStateOf(0) }
    var field by remember { mutableStateOf("Fabric 1.21.4") }
    PageScaffold(
        title = "Bricks",
        subtitle = "Every building block, one rule each",
        onBack = {},
        actions = {
            IconAction(Icons.Filled.Search, "Search", {})
            IconAction(Icons.Filled.MoreVert, "More", {})
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = PageMargin,
                end = PageMargin,
                top = padding.calculateTopPadding(),
                bottom = maxOf(padding.calculateBottomPadding(), WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()) + Space.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(SegmentGap),
        ) {
            if (section == 0 || section == 1) {
                item { Label("MainButton: one per screen, the main action. SecondaryButton: every other action.") }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        MainButton("Play", {}, icon = Icons.Filled.PlayArrow)
                        SecondaryButton("Open folder", {}, icon = Icons.Filled.Folder)
                        SecondaryButton("Delete", {}, icon = Icons.Filled.Delete, destructive = true)
                        MainButton("Disabled", {}, enabled = false)
                    }
                }
                item { RowButton("Row button", {}) }
                item { Label("IconAction: every icon-only action, a round tonal container. IconToggle when it stays on.") }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                        IconAction(Icons.Filled.Refresh, "Refresh", {})
                        IconAction(Icons.Filled.Add, "Add", {})
                        IconToggle(Icons.Filled.ViewModule, "Grid", grid, { grid = it })
                        IconToggle(Icons.Filled.Warning, "Wrap", wrap, { wrap = it })
                    }
                }
                item {
                    BrickCard(CardGap) {
                        Text("Inside a card or row: place = Segment", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            IconAction(Icons.Filled.Refresh, "Refresh", {}, place = IconPlace.Segment)
                            IconAction(Icons.Filled.Delete, "Delete", {}, place = IconPlace.Segment)
                            IconToggle(Icons.Filled.ViewModule, "Grid", grid, { grid = it }, place = IconPlace.Segment)
                        }
                    }
                }
                item { Label("InlineIcon: no container, only inside an element that is its container (field, toolbar).") }
                item {
                    BrickField(field, { field = it }, Modifier.fillMaxWidth(), label = "Name", trailingIcon = { InlineIcon(Icons.Filled.Close, "Clear", { field = "" }) })
                }
                item { Label("DialogButton: only in dialogs.") }
                item {
                    BrickCard(CardGap, tone = Tone.Neutral) {
                        Text("Delete this world?", style = MaterialTheme.typography.headlineSmall)
                        Text("It goes to the trash folder of this game.", style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End)) {
                            DialogButton("Cancel", {})
                            DialogButton("Delete", {}, destructive = true)
                        }
                    }
                }
                item { Label("MainFab: a floating main action.") }
                item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { MainFab("Add account", Icons.Filled.Add, {}) } }
            }
            if (section == 0 || section == 2) {
                item { Label("SegmentedRow: the only list row. Groups join with 4 dp corners inside, 20 dp outside.") }
                group(
                    "rows", header = { "Group header" },
                    rows = listOf(
                        GroupRow("a") { SegmentedRow(it, "Sodium", body = "Rendering engine, 0.6.5", leading = { IconBadge(Icons.Filled.Extension) }, onClick = {}) },
                        GroupRow("b") { SegmentedSwitchRow(it, "Show FPS", on, { on = it }, body = "A counter in the corner") },
                        GroupRow("c") { SegmentedRow(it, "Open folder", leading = { IconBadge(Icons.Filled.Folder) }, trailing = { IconAction(Icons.Filled.MoreVert, "More", {}, place = IconPlace.Segment) }) },
                        GroupRow("d") { SegmentedBox(it) { ConnectedChoice(listOf(Choice(0, "Auto"), Choice(1, "Low"), Choice(2, "High")), choice, { choice = it }) } },
                    ),
                )
                item { Label("BrickChip: the only chip, a filter chip.") }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        listOf("Mods", "Packs", "Shaders").forEachIndexed { i, s -> BrickChip(s, chip == i, { chip = i }) }
                    }
                }
            }
            if (section == 0 || section == 3) {
                item { Label("BrickCard: the one card, 28 dp corners, 20 dp inside, colored by tone.") }
                item {
                    BrickCard(CardGap, onClick = {}) {
                        Text("Neutral card", style = MaterialTheme.typography.titleMedium)
                        Text("For content that is not a list: a summary, a preview.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                item { NoticeCard(Icons.Filled.Inventory2, "Accent", CardGap, body = "The hero of a screen.", tone = Tone.Accent) }
                item { NoticeCard(Icons.Filled.Search, "Info", CardGap, body = "Something worth knowing.", tone = Tone.Info) }
                item {
                    NoticeCard(Icons.Filled.Thermostat, "Warning", CardGap, body = "The phone is hot.", tone = Tone.Warning) {
                        SecondaryButton("Details", {})
                    }
                }
                item { NoticeCard(Icons.Filled.Warning, "Error", CardGap, body = "Couldn't download.", tone = Tone.Error) }
                item { Label("Progress: TaskProgress for long work, LoadingIndicator inline, EmptyState when nothing is there.") }
                item { TaskProgress("Downloading Fabric", "libraries 12 of 40", 0.3f, onCancel = {}, modifier = CardGap) }
                item { Row(Modifier.padding(Space.s)) { LoadingIndicator(Modifier.size(48.dp)) } }
                item {
                    Box(Modifier.fillMaxWidth().height(360.dp)) {
                        EmptyState(Icons.Filled.Extension, "No mods yet", "Mods you add show up here.", actionLabel = "Browse mods", onAction = {})
                    }
                }
            }
        }
    }
}
