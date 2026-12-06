package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarScrollBehavior
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.core.model.Account

/**
 * Play with Prism's "Launch as": the leading part plays with the default account, the
 * trailing chevron lists accounts and picking one plays as it, for this launch only. The leading part
 * is an icon on phones and "▶ Play" from 600 dp up; [label] names the game for TalkBack. A controller's Start plays too.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlaySplitButton(
    label: String,
    onPlay: () -> Unit,
    accounts: List<Account>,
    defaultAccountId: String?,
    onPlayAs: (Account) -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    enabled: Boolean = true,
    height: Dp = SplitButtonDefaults.MediumContainerHeight,
) {
    var open by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val rotation by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
    val iconSize = SplitButtonDefaults.leadingButtonIconSizeFor(height)
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp
    StartAction(enabled && !busy) {
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        onPlay()
    }
    SplitButtonLayout(
        leadingButton = {
            SplitButtonDefaults.LeadingButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onPlay()
                },
                enabled = enabled && !busy,
                shapes = SplitButtonDefaults.leadingButtonShapesFor(height),
                contentPadding = SplitButtonDefaults.MediumLeadingButtonContentPadding,
                modifier = Modifier.focusRing(SplitButtonDefaults.leadingButtonShapesFor(height).shape).heightIn(min = height).semantics { contentDescription = label },
            ) {
                if (busy) LoadingIndicator(Modifier.size(iconSize + 8.dp), color = LocalContentColor.current)
                else Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(iconSize + 4.dp))
                if (wide) {
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.launch_play), style = MaterialTheme.typography.titleMedium)
                }
            }
        },
        trailingButton = {
            val launchAs = stringResource(R.string.launch_as)
            Box {
                SplitButtonDefaults.TrailingButton(
                    checked = open,
                    onCheckedChange = { open = it },
                    enabled = enabled && !busy && accounts.isNotEmpty(),
                    shapes = SplitButtonDefaults.trailingButtonShapesFor(height),
                    contentPadding = SplitButtonDefaults.MediumTrailingButtonContentPadding,
                    modifier = Modifier.focusRing(SplitButtonDefaults.trailingButtonShapesFor(height).let { if (open) it.checkedShape ?: it.shape else it.shape }).heightIn(min = height).semantics {
                        contentDescription = launchAs
                        stateDescription = ""
                    },
                ) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier.size(SplitButtonDefaults.trailingButtonIconSizeFor(height)).graphicsLayer { rotationZ = rotation },
                    )
                }
                LaunchAsMenu(open, accounts, defaultAccountId, onDismiss = { open = false }, onPick = { open = false; onPlayAs(it) })
            }
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LaunchAsMenu(open: Boolean, accounts: List<Account>, defaultAccountId: String?, onDismiss: () -> Unit, onPick: (Account) -> Unit) {
    DropdownMenuPopup(expanded = open, onDismissRequest = onDismiss) {
        MenuFocus(onDismiss) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            Text(
                stringResource(R.string.launch_as_account),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            accounts.forEachIndexed { i, a ->
                val trailing: (@Composable () -> Unit)? = when {
                    a.id == defaultAccountId -> { { Icon(Icons.Filled.Check, stringResource(R.string.launch_as_default)) } }
                    a.isOffline -> { { Text(stringResource(R.string.launch_as_offline), style = MaterialTheme.typography.labelMedium) } }
                    else -> null
                }
                DropdownMenuItem(
                    onClick = { onPick(a) },
                    text = { Text(a.username) },
                    leadingIcon = { Icon(Icons.Filled.AccountCircle, contentDescription = null) },
                    shape = MenuDefaults.itemShape(i, accounts.size).shape,
                    trailingContent = trailing,
                    modifier = Modifier.focusRing(MenuDefaults.itemShape(i, accounts.size).shape),
                )
            }
        }
        }
    }
}

/**
 * A floating toolbar with [play] beside it. The toolbar's own FAB slot is sized for a FAB, so a split button
 * placed there is squeezed and its Play half ends up under the toolbar.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ToolbarWithPlay(
    play: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    scrollBehavior: FloatingToolbarScrollBehavior? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = if (scrollBehavior == null) modifier else with(scrollBehavior) { modifier.floatingScrollBehavior() },
    ) {
        // Outside the FAB layout the toolbar fills the height it is offered.
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
            modifier = Modifier.height(IntrinsicSize.Min),
            content = content,
        )
        play()
    }
}
