package com.phonelauncher.app.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemShapes
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString

/**
 * [destructive] draws the entry in the error red, for Delete and the like. [leading] replaces [icon] when the entry
 * needs more than an icon, like an account's head; [trailing] sits at the end of an entry that isn't [selected].
 */
class MenuEntry(
    val text: String,
    val icon: ImageVector? = null,
    val selected: Boolean? = null,
    val destructive: Boolean = false,
    val leading: (@Composable () -> Unit)? = null,
    val trailing: (@Composable () -> Unit)? = null,
    val onClick: () -> Unit,
)

/** A Material 3 Expressive menu: one rounded group on surfaceContainer, with item shapes that follow their position. */
@Composable
fun ExpressiveMenu(expanded: Boolean, onDismissRequest: () -> Unit, entries: List<MenuEntry>) {
    GroupedMenu(expanded, onDismissRequest, groups = listOf(entries))
}

/** Like the single-group menu, with a gap between [groups] where Material 2 would draw a divider. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GroupedMenu(expanded: Boolean, onDismissRequest: () -> Unit, groups: List<List<MenuEntry>>) {
    val shown = groups.filter { it.isNotEmpty() }
    // An empty popup would still catch the next tap outside it.
    if (shown.isEmpty()) return
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismissRequest) {
        MenuFocus(onDismissRequest) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown.forEachIndexed { g, entries ->
                    if (g > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
                    DropdownMenuGroup(shapes = MenuDefaults.groupShape(g, shown.size), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        entries.forEachIndexed { i, e -> Item(e, MenuDefaults.itemShape(i, entries.size)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Item(e: MenuEntry, shapes: MenuItemShapes) {
    val red = if (e.destructive) destructiveContent() else null
    val icon: (@Composable () -> Unit)? = e.leading ?: e.icon?.let { { Icon(it, null, tint = red ?: LocalContentColor.current) } }
    val text: @Composable () -> Unit = { Text(e.text, color = red ?: Color.Unspecified) }
    if (e.selected != null) {
        SelectableDropdownMenuItem(
            selected = e.selected,
            onClick = e.onClick,
            text = text,
            shapes = shapes,
            leadingIcon = icon,
            colors = MenuDefaults.selectableItemColors(),
            modifier = Modifier.focusRing(if (e.selected) shapes.selectedShape else shapes.shape),
        )
    } else {
        DropdownMenuItem(
            onClick = e.onClick,
            text = text,
            shape = shapes.shape,
            leadingIcon = icon,
            trailingContent = e.trailing,
            // The item reports itself as an unchecked toggle; a plain action is a button.
            modifier = Modifier.focusRing(shapes.shape).clearAndSetSemantics {
                role = Role.Button
                this.text = AnnotatedString(e.text)
                onClick { e.onClick(); true }
            },
        )
    }
}

/**
 * A menu's focus: its own ring, A and B mapped (a popup has no dialog window to hook), and the first entry focused
 * when it opens, or as soon as a controller is used in a menu that touch opened.
 */
@Composable
internal fun MenuFocus(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val mode = LocalInputModeManager.current.inputMode
    LaunchedEffect(mode) {
        withFrameNanos {}
        withFrameNanos {}
        if (!hasFocus) runCatching { requester.requestFocus(FocusDirection.Enter) }
    }
    FocusRingHost(gamepadPopupKeys(onDismissRequest)) {
        FocusScreen(active = true) {
            Column(Modifier.focusRequester(requester).onFocusChanged { hasFocus = it.hasFocus }.focusGroup()) { content() }
        }
    }
}
