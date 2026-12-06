package com.phonelauncher.app.ui.content

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BarTitle
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.FloatingBarGap
import com.phonelauncher.app.ui.components.LauncherTopBar
import com.phonelauncher.app.ui.components.launcherTopBarScroll
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.reportHeight
import com.phonelauncher.app.ui.components.BarControls
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** What a content page shows in its top bar and floating toolbar. */
class ContentPageBars(
    val title: String,
    val subtitle: String?,
    val onBack: () -> Unit,
    val overflow: List<MenuEntry> = emptyList(),
    /** Selection mode's bar: icon buttons, then its overflow. */
    val selectionActions: @Composable RowScope.() -> Unit = {},
    val selectionOverflow: List<MenuEntry> = emptyList(),
    val toolbar: (@Composable RowScope.() -> Unit)? = null,
    val fab: (@Composable () -> Unit)? = null,
)

/**
 * The scaffold every content page shares: page title with the instance as subtitle, Search and overflow, a
 * floating toolbar with a FAB, and a contextual bar while rows are selected. [content] gets the space to keep
 * clear at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ContentPage(
    bars: ContentPageBars,
    selected: Int,
    onClearSelection: () -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    snackbar: SnackbarHostState,
    searchable: Boolean = true,
    content: @Composable (bottom: Dp) -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    BackHandler(selected > 0) { onClearSelection() }
    BackHandler(selected == 0 && searching) {
        searching = false
        onQuery("")
    }
    val scroll = launcherTopBarScroll()
    val density = LocalDensity.current
    var toolbarHeight by remember { mutableStateOf(64.dp) }
    val launchCard = LocalLaunchCardHeight.current
    val hasBar = bars.toolbar != null || bars.fab != null
    val barSpace by AppMotion.animateNonNegativeDpAsState(
        if (hasBar && selected == 0) toolbarHeight + FloatingBarGap * 2 else FloatingBarGap,
        min = FloatingBarGap,
        label = "contentBarSpace",
    )
    val bottom = barSpace + launchCard + Space.m
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = LauncherSurfaces.page,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = bottom - FloatingBarGap)) },
        topBar = {
            val swap = AppMotion.barFadeThrough()
            AnimatedContent(
                targetState = selected > 0,
                transitionSpec = { swap },
                label = "contentTopBar",
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        title = { BarTitle(pluralStringResource(R.plurals.content_selected, selected, selected)) },
                        navigationIcon = { BarControls { InlineIcon(Icons.Filled.Close, stringResource(R.string.content_clear_selection), onClearSelection) } },
                        actions = {
                            BarControls {
                                bars.selectionActions(this)
                                Overflow(bars.selectionOverflow, inline = true)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                } else {
                    LauncherTopBar(
                        title = bars.title,
                        scroll = scroll,
                        onBack = bars.onBack,
                        subtitle = bars.subtitle,
                        actions = {
                            if (searchable && !searching) {
                                IconAction(Icons.Filled.Search, stringResource(R.string.content_search), { searching = true })
                            }
                            Overflow(bars.overflow)
                        },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                AnimatedVisibility(searching && selected == 0, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) { SearchField(query, onQuery, onClose = { searching = false; onQuery("") }) }
                Box(Modifier.weight(1f)) { content(bottom) }
            }
            AnimatedVisibility(
                visible = selected == 0 && hasBar,
                enter = AppMotion.riseIn(),
                exit = AppMotion.sinkOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                HorizontalFloatingToolbar(
                    expanded = true,
                    colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
                    floatingActionButton = { bars.fab?.invoke() },
                    modifier = Modifier
                        .padding(bottom = FloatingBarGap + launchCard)
                        .reportHeight(density) { toolbarHeight = it },
                ) { bars.toolbar?.invoke(this) }
            }
        }
    }
}

@Composable
private fun Overflow(entries: List<MenuEntry>, inline: Boolean = false) {
    if (entries.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        if (inline) {
            InlineIcon(Icons.Filled.MoreVert, stringResource(R.string.content_more), { open = true })
        } else {
            IconAction(Icons.Filled.MoreVert, stringResource(R.string.content_more), { open = true })
        }
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = entries.map { e -> MenuEntry(e.text, e.icon, e.selected) { open = false; e.onClick() } },
        )
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    BrickField(
        value = query,
        onValueChange = onQuery,
        placeholder = stringResource(R.string.content_search),
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
            InlineIcon(Icons.Filled.Clear, stringResource(R.string.content_clear_search), { if (query.isEmpty()) onClose() else onQuery("") })
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = Space.s).focusRequester(focus),
    )
}

/** The page's main action, beside the floating toolbar. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ToolbarFab(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = onClick) { Icon(icon, label) }
}

fun contentPadding(bottom: Dp) = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = bottom)
