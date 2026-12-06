package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LeadingIconTab
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.phonelauncher.app.ui.motion.rememberHaptics
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.app.ui.theme.LauncherColors

private val TabPadding = 16.dp
private val TabIconSize = 18.dp
private val TabIconWidth = TabIconSize + 8.dp
private val TabRing = RoundedCornerShape(percent = 50)

/**
 * L1 and R1 on a controller pick the tab before or after the current one, on whichever tabs were shown last.
 *
 * The tabs of a page: one row of labels under the top bar with the M3 indicator under the picked one. Labels get an
 * inline icon when the row has room for them, drop it when it doesn't, and the row scrolls sideways when even the
 * labels don't fit side by side, so it stays one row at any font size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PageTabs(
    tabs: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val haptics = rememberHaptics()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.titleSmall
    val accent = LauncherColors.accentText
    val index = tabs.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    val pick = { value: T ->
        if (value != selected) haptics.tick()
        onSelect(value)
    }
    val requesters = remember(tabs.size) { List(tabs.size) { FocusRequester() } }
    val inputMode = LocalInputModeManager.current
    val shift by rememberUpdatedState { by: Int ->
        val next = (index + by).coerceIn(0, tabs.lastIndex)
        if (next != index) {
            pick(tabs[next].value)
            if (inputMode.inputMode == InputMode.Keyboard) runCatching { requesters[next].requestFocus() }
        }
    }
    val window = LocalView.current.rootView
    val live = LocalFocusScreenActive.current
    DisposableEffect(window, live) {
        val unregister = if (live) TabShortcuts.register(window) { shift(it) } else ({})
        onDispose { unregister() }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widest = with(density) { tabs.maxOf { measurer.measure(it.label, style, maxLines = 1).size.width.toDp() } }
        val slot = maxWidth / tabs.size
        val withIcons = tabs.all { it.icon != null } && widest + TabIconWidth + TabPadding * 2 <= slot
        val fits = widest + TabPadding * 2 <= slot
        val content: @Composable () -> Unit = {
            tabs.forEachIndexed { i, t ->
                val tabModifier = Modifier.focusRequester(requesters[i]).focusRing(TabRing)
                val label = @Composable { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (withIcons) {
                    LeadingIconTab(
                        selected = t.value == selected,
                        onClick = { pick(t.value) },
                        text = label,
                        icon = { Icon(t.icon!!, null, Modifier.size(TabIconSize)) },
                        modifier = tabModifier,
                        selectedContentColor = accent,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Tab(
                        selected = t.value == selected,
                        onClick = { pick(t.value) },
                        text = label,
                        modifier = tabModifier,
                        selectedContentColor = accent,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (fits) {
            PrimaryTabRow(
                selectedTabIndex = index,
                containerColor = LauncherSurfaces.page,
                contentColor = accent,
                indicator = {
                    TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(index, matchContentSize = true), width = Dp.Unspecified, color = accent)
                },
                divider = {},
                tabs = content,
            )
        } else {
            PrimaryScrollableTabRow(
                selectedTabIndex = index,
                containerColor = LauncherSurfaces.page,
                contentColor = accent,
                edgePadding = PageMargin,
                indicator = {
                    TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(index, matchContentSize = true), width = Dp.Unspecified, color = accent)
                },
                divider = {},
                tabs = content,
            )
        }
    }
}

/** How far a block above a scrolling page has been pushed up by that page's scroll. */
@Stable
class ScrollAway {
    internal var height by mutableIntStateOf(0)
    internal var offset by mutableFloatStateOf(0f)

    fun reset() {
        offset = 0f
    }

    /** Brings the block back with [spec] instead of at once; pass the theme's default spatial spec. */
    suspend fun animateReset(spec: AnimationSpec<Float> = spring()) {
        if (offset == 0f) return
        animate(offset, 0f, animationSpec = spec) { value, _ -> offset = value }
    }

    /** Pass to a parent's `nestedScroll`: scrolling the page up pushes the block away, scrolling back down at the top brings it back. */
    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y >= 0f || offset <= -height) return Offset.Zero
            val next = (offset + available.y).coerceAtLeast(-height.toFloat())
            val used = next - offset
            offset = next
            return Offset(0f, used)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (available.y <= 0f || offset >= 0f) return Offset.Zero
            val next = (offset + available.y).coerceAtMost(0f)
            val used = next - offset
            offset = next
            return Offset(0f, used)
        }
    }
}

/** The block that [ScrollAway] pushes up: it keeps its size for measuring and gives the space it has left to the page below. */
fun Modifier.scrollAway(state: ScrollAway): Modifier = clipToBounds().layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (state.height == 0 && placeable.height > 0) state.offset = 0f
    state.height = placeable.height
    state.offset = state.offset.coerceIn(-placeable.height.toFloat(), 0f)
    val shown = (placeable.height + state.offset).toInt().coerceIn(0, placeable.height)
    layout(placeable.width, shown) { placeable.placeRelative(0, shown - placeable.height) }
}
