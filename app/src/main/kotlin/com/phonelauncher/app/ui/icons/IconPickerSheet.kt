package com.phonelauncher.app.ui.icons

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.defaultIconFrame
import com.phonelauncher.app.ui.components.instanceFrameShape
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.components.rememberHideSheet
import com.phonelauncher.app.ui.motion.rememberHaptics
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.SavedIcon
import com.phonelauncher.app.ui.components.focusRing

/** What a screen does when someone picks, adds, frames, or deletes an instance icon. */
class IconHooks(
    val onPick: (instanceId: String, key: String) -> Unit,
    val onImage: (instanceId: String, Uri) -> Unit,
    val onFrame: (instanceId: String, frame: IconFrame?) -> Unit = { _, _ -> },
    val onDeleteSaved: (key: String) -> Unit = {},
    val onRefreshSaved: () -> Unit = {},
    val savedIcons: List<SavedIcon> = emptyList(),
    val legacyKey: (instanceId: String) -> String? = { null },
    /** [onFrame] gets the picked frame as is, even the loader's own, for an instance whose loader can still change. */
    val keepPickedFrame: Boolean = false,
)

private val Tile = 56.dp
private val FrameTile = 44.dp

/** Prism's icon picker as a sheet: M3 Expressive frame shapes, saved custom and modpack icons, built-in icons, and "Choose image". */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun IconPickerSheet(instance: Instance, hooks: IconHooks, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { hooks.onRefreshSaved() }
    BrickSheet(onDismiss, title = stringResource(R.string.icon_change), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        val hide = rememberHideSheet()
        val hideAndRun = rememberHideAndRun()
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                hideAndRun { hooks.onImage(instance.id, uri) }
            }
        }
        val pick = { key: String ->
            hideAndRun { hooks.onPick(instance.id, key) }
        }
        val current = instance.icon
        val effectiveCurrent =
            if (InstanceIcon.isFile(current) && InstanceIcon.savedId(current) == null) {
                hooks.legacyKey(instance.id) ?: current
            } else {
                current
            }
        val activeFrame = instance.iconFrame
        val activeShape = instanceFrameShape(activeFrame, instance.loader, Tile)
        val activeRingShape = instanceFrameShape(activeFrame, instance.loader, Tile + 12.dp)

        GroupHeader(stringResource(R.string.icon_frame), first = true)
        val effectiveFrame = activeFrame ?: defaultIconFrame(instance.loader)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(IconFrame.entries, key = { it.name }) { frame ->
                val ringShape = instanceFrameShape(frame, instance.loader, FrameTile + 12.dp)
                Choice(
                    label = stringResource(frameLabel(frame)),
                    selected = effectiveFrame == frame,
                    shape = ringShape,
                    onClick = { hooks.onFrame(instance.id, if (hooks.keepPickedFrame) frame else storedFrame(instance.loader, frame)) },
                ) {
                    InstanceIconView(instance.id, effectiveCurrent, instance.loader, FrameTile, frame = frame)
                }
            }
        }

        GroupHeader(stringResource(R.string.instance_icon))
        var menuFor by remember { mutableStateOf<String?>(null) }
        val haptics = rememberHaptics()
        val customLabel = stringResource(R.string.icon_custom)
        val deleteLabel = stringResource(R.string.icon_delete)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Space.m),
            maxItemsInEachRow = 4,
            modifier = Modifier.fillMaxWidth(),
        ) {
            hooks.savedIcons.forEach { saved ->
                val isSelected = effectiveCurrent == saved.key
                Box {
                    Choice(
                        label = customLabel,
                        selected = isSelected,
                        shape = activeRingShape,
                        onClick = { if (current == saved.key) hide() else pick(saved.key) },
                        onLongClick = {
                            haptics.longPress()
                            menuFor = saved.key
                        },
                        onLongClickLabel = deleteLabel,
                    ) {
                        InstanceIconView(instance.id, saved.key, instance.loader, Tile, frame = activeFrame)
                    }
                    ExpressiveMenu(
                        expanded = menuFor == saved.key,
                        onDismissRequest = { menuFor = null },
                        entries = listOf(
                            MenuEntry(deleteLabel, Icons.Filled.Delete, destructive = true) {
                                menuFor = null
                                hooks.onDeleteSaved(saved.key)
                            },
                        ),
                    )
                }
            }
            if (InstanceIcon.isFile(effectiveCurrent) && hooks.savedIcons.none { it.key == effectiveCurrent }) {
                Choice(customLabel, selected = true, shape = activeRingShape, onClick = hide) {
                    InstanceIconView(instance.id, effectiveCurrent, instance.loader, Tile, frame = activeFrame)
                }
            }
            Choice(stringResource(R.string.icon_default), selected = current == InstanceIcon.DEFAULT, shape = activeRingShape, onClick = { pick(InstanceIcon.DEFAULT) }) {
                InstanceIconView(instance.id, InstanceIcon.DEFAULT, instance.loader, Tile, frame = activeFrame)
            }
            PixelIcons.all.forEach { icon ->
                Choice(stringResource(icon.label), selected = current == icon.key, shape = activeRingShape, onClick = { pick(icon.key) }) {
                    PixelIconTile(icon, Tile, shape = activeShape)
                }
            }
        }
        SecondaryButton(
            stringResource(R.string.icon_choose_image),
            { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            modifier = Modifier.align(Alignment.CenterHorizontally),
            icon = Icons.Filled.Image,
        )
    }
}

/** The loader's own frame is stored as null, so it keeps following the loader. */
internal fun storedFrame(loader: com.phonelauncher.core.model.Loader, frame: IconFrame): IconFrame? =
    frame.takeUnless { it == defaultIconFrame(loader) }

private fun frameLabel(frame: IconFrame): Int = when (frame) {
    IconFrame.CLOVER_4 -> R.string.icon_frame_clover
    IconFrame.COOKIE_4 -> R.string.icon_frame_cookie_4
    IconFrame.COOKIE_6 -> R.string.icon_frame_cookie_6
    IconFrame.COOKIE_7 -> R.string.icon_frame_cookie_7
    IconFrame.COOKIE_9 -> R.string.icon_frame_cookie_9
    IconFrame.COOKIE_12 -> R.string.icon_frame_cookie_12
    IconFrame.SUNNY -> R.string.icon_frame_sunny
    IconFrame.CIRCLE -> R.string.icon_frame_circle
    IconFrame.ROUNDED_SQUARE -> R.string.icon_frame_rounded_square
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Choice(
    label: String,
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val ring = 3.dp
    val clickModifier = if (onLongClick != null) {
        Modifier
            .clip(shape)
            .focusRing(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
            )
    } else {
        Modifier
            .clip(shape)
            .focusRing(shape)
            .clickable(onClick = onClick)
    }
    Surface(
        shape = shape,
        color = Color.Transparent,
        border = BorderStroke(ring, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
        modifier = clickModifier
            .defaultMinSize(minWidth = Scale.TouchTarget, minHeight = Scale.TouchTarget)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                this.selected = selected
                role = Role.RadioButton
                if (onLongClick != null && onLongClickLabel != null) {
                    customActions = listOf(CustomAccessibilityAction(onLongClickLabel) { onLongClick(); true })
                }
            },
    ) {
        Box(Modifier.padding(ring * 2), contentAlignment = Alignment.Center) { content() }
    }
}
