package com.phonelauncher.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** The round back button of the large top bar. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BackButton(onClick: () -> Unit) {
    val colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)
    CompositionLocalProvider(LocalFocusInBar provides true) {
        RingedControl(CircleShape, Modifier) { m ->
            FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), colors = colors, modifier = m) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
        }
    }
}

/**
 * Marks the actions of a top bar built by hand as bar controls, like [LauncherTopBar] does with its own, so a page
 * opened with a controller starts in its content and lands on the bar only when the content has nothing to focus.
 */
@Composable
fun BarControls(content: @Composable () -> Unit) = CompositionLocalProvider(LocalFocusInBar provides true, content)

/**
 * The scroll behavior for [LauncherTopBar]. The large bar collapses to a small one; the small bar of a short window
 * stays, since collapsing it would take the title and back button off the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun launcherTopBarScroll(): TopAppBarScrollBehavior =
    if (shortWindow()) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

/** A large top bar that collapses on scroll; it grows with the font size so big text still fits. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LauncherTopBar(
    title: String,
    scroll: TopAppBarScrollBehavior,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    brand: Boolean = false,
) {
    val grow = 1f + (LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f) * 0.35f
    val colors = TopAppBarDefaults.topAppBarColors(
        containerColor = LauncherSurfaces.page,
        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
    val barActions: @Composable RowScope.() -> Unit = { CompositionLocalProvider(LocalFocusInBar provides true) { actions() } }
    val back: @Composable () -> Unit = { onBack?.let { BackButton(it) } }
    // A short window (landscape, split screen) gets the small bar so the page keeps its content.
    // The home bar shows only the logo, in the same row as the actions.
    if (shortWindow() || brand) {
        TopAppBar(
            title = { if (!brand) BarTitle(title, maxLines = 1) },
            subtitle = { subtitle?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            navigationIcon = { if (brand) BrandLogo() else back() },
            actions = barActions,
            expandedHeight = TopAppBarDefaults.TopAppBarExpandedHeight * grow,
            colors = colors,
            scrollBehavior = scroll,
        )
        return
    }
    val base = if (subtitle != null) TopAppBarDefaults.LargeFlexibleAppBarWithSubtitleExpandedHeight else TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight
    val collapsed by remember(scroll) { derivedStateOf { scroll.state.collapsedFraction > 0.5f } }
    LargeFlexibleTopAppBar(
        title = { BarTitle(title, maxLines = if (collapsed) 1 else 2) },
        subtitle = subtitle?.let { { if (!collapsed) Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        navigationIcon = back,
        actions = barActions,
        expandedHeight = base * grow,
        colors = colors,
        scrollBehavior = scroll,
    )
}

@Composable
private fun BrandLogo() {
    Image(
        painterResource(R.drawable.logo_block),
        contentDescription = stringResource(R.string.app_name),
        modifier = Modifier.padding(start = Space.s).size(Scale.Logo),
    )
}

/** Applies medium weight on top of the active top-bar title style so titles stand out from row text. */
@Composable
fun BarTitle(title: String, maxLines: Int = 1) {
    ProvideTextStyle(LocalTextStyle.current.merge(TextStyle(fontWeight = FontWeight.Medium))) {
        Text(title, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** A grouped page: page-colored background, collapsing large title, round back button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScaffold(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = launcherTopBarScroll()
    val keyboard = padKeyboardInset()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = LauncherSurfaces.page,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = { LauncherTopBar(title, scroll, onBack, subtitle, actions) },
        snackbarHost = snackbarHost,
        bottomBar = bottomBar,
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        // The controller keyboard covers the bottom of the page; the extra room lets a field near the end scroll above it.
        val dir = LocalLayoutDirection.current
        content(
            if (keyboard <= padding.calculateBottomPadding()) {
                padding
            } else {
                PaddingValues(
                    start = padding.calculateStartPadding(dir),
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(dir),
                    bottom = keyboard,
                )
            },
        )
    }
}

/** Under 480 dp tall, the compact height class: landscape phones and split screen. */
@Composable
fun shortWindow(): Boolean {
    val density = LocalDensity.current
    return with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
}
