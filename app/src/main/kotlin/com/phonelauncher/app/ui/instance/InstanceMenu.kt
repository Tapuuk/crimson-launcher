package com.phonelauncher.app.ui.instance

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.GroupedMenu
import com.phonelauncher.app.ui.components.MenuEntry

/** What an instance's menu can do. A null action is left out of the menu, never shown disabled. */
class InstanceMenuActions(
    val onPlay: (String) -> Unit,
    val onEdit: ((String) -> Unit)? = null,
    val onChangeIcon: ((String) -> Unit)? = null,
    val onChangeGroup: ((String) -> Unit)? = null,
    val ops: InstanceOpsHooks? = null,
)

/** Prism's instance context menu, in the order of its right-hand column. Used by tile long-press and the launch bar. */
@Composable
fun InstanceMenu(instanceId: String, actions: InstanceMenuActions, expanded: Boolean, onDismiss: () -> Unit) {
    val run = { action: (String) -> Unit -> { onDismiss(); action(instanceId) } }
    GroupedMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        groups = listOf(
            listOfNotNull(
                MenuEntry(stringResource(R.string.home_play), Icons.Filled.PlayArrow, onClick = run(actions.onPlay)),
                actions.onEdit?.let { MenuEntry(stringResource(R.string.instance_menu_edit), Icons.Filled.Edit, onClick = run(it)) },
            ),
            listOfNotNull(
                actions.ops?.let { MenuEntry(stringResource(R.string.instance_rename), Icons.Filled.DriveFileRenameOutline, onClick = run(it.rename)) },
                actions.onChangeIcon?.let { MenuEntry(stringResource(R.string.icon_change), Icons.Filled.Image, onClick = run(it)) },
                actions.onChangeGroup?.let { MenuEntry(stringResource(R.string.group_change), Icons.AutoMirrored.Filled.DriveFileMove, onClick = run(it)) },
                actions.ops?.let { MenuEntry(stringResource(R.string.instance_copy), Icons.Filled.ContentCopy, onClick = run(it.copy)) },
            ),
            listOfNotNull(
                actions.ops?.let { MenuEntry(stringResource(R.string.instance_create_shortcut), Icons.Filled.AddToHomeScreen, onClick = run(it.createShortcut)) },
                actions.ops?.let { MenuEntry(stringResource(R.string.instance_open_folder), Icons.Filled.Folder, onClick = run(it.openFolder)) },
            ),
            listOfNotNull(
                actions.ops?.let { ops -> MenuEntry(stringResource(R.string.instance_delete), Icons.Filled.Delete, destructive = true, onClick = run { id -> ops.delete(id) }) },
            ),
        ).filter { it.isNotEmpty() },
    )
}

/** The menu's actions for TalkBack, so nothing depends on a long press. */
@Composable
fun instanceCustomActions(instanceId: String, actions: InstanceMenuActions): List<CustomAccessibilityAction> {
    fun action(label: String, block: (String) -> Unit) = CustomAccessibilityAction(label) { block(instanceId); true }
    return listOfNotNull(
        action(stringResource(R.string.home_play), actions.onPlay),
        actions.onEdit?.let { action(stringResource(R.string.instance_menu_edit), it) },
        actions.ops?.let { action(stringResource(R.string.instance_rename), it.rename) },
        actions.onChangeIcon?.let { action(stringResource(R.string.icon_change), it) },
        actions.onChangeGroup?.let { action(stringResource(R.string.group_change), it) },
        actions.ops?.let { action(stringResource(R.string.instance_copy), it.copy) },
        actions.ops?.let { action(stringResource(R.string.instance_create_shortcut), it.createShortcut) },
        actions.ops?.let { action(stringResource(R.string.instance_open_folder), it.openFolder) },
        actions.ops?.let { ops -> action(stringResource(R.string.instance_delete)) { id -> ops.delete(id) } },
    )
}
