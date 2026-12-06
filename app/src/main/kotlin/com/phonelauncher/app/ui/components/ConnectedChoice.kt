package com.phonelauncher.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.ToggleButtonSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.motion.rememberHaptics

class Choice<T>(val value: T, val label: String, val icon: ImageVector? = null, val detail: String? = null)

private val ItemPadding = 16.dp
private val CompactPadding = 12.dp
private val IconWidth = 18.dp + 8.dp

// Measured label widths round down; this keeps a label that only just fits from losing its last word.
private val RoundingBuffer = 2.dp

private enum class ChoiceLayout { Row, CompactRow, Vertical }

/**
 * A single-choice row drawn as one connected pill: 2 dp gaps, round outer ends, small inner
 * corners, and the picked button morphing to a full pill with a check. When the icons and check
 * don't fit, the buttons drop them and show the label alone, the picked one still a full pill. When
 * the labels can't fit side by side (long words, big fonts, or [vertical]), it becomes a vertical connected list.
 * On a page without tabs, a controller's L1 and R1 pick the previous and next option.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> ConnectedChoice(
    options: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    vertical: Boolean = false,
) {
    if (options.isEmpty()) return
    val haptics = rememberHaptics()
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val colors = ToggleButtonDefaults.colors(
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        checkedContainerColor = MaterialTheme.colorScheme.secondary,
        checkedContentColor = MaterialTheme.colorScheme.onSecondary,
    )
    val pick = { value: T ->
        if (value != selected) haptics.tick()
        onSelect(value)
    }
    val requesters = remember(options.size) { List(options.size) { FocusRequester() } }
    var hasFocus by remember { mutableStateOf(false) }
    val shift by rememberUpdatedState { by: Int ->
        val index = options.indexOfFirst { it.value == selected }.coerceAtLeast(0)
        val next = (index + by).coerceIn(0, options.lastIndex)
        if (enabled && next != index) {
            pick(options[next].value)
            if (hasFocus) runCatching { requesters[next].requestFocus() }
        }
    }
    val window = LocalView.current.rootView
    val live = LocalFocusScreenActive.current
    DisposableEffect(window, live) {
        val unregister = if (live) TabShortcuts.registerChoice(TabShortcuts.ChoiceShortcut({ hasFocus }, { shift(it) }, window)) else ({})
        onDispose { unregister() }
    }
    BoxWithConstraints(modifier.fillMaxWidth().onFocusChanged { hasFocus = it.hasFocus }.selectableGroup()) {
        val gap = ButtonGroupDefaults.ConnectedSpaceBetween
        val widestLabel = with(density) { options.maxOf { o -> measurer.measure(o.label, style, maxLines = 1).size.width.toDp() } }
        // The check replaces the option's icon when picked, so each button needs one icon slot.
        val wide = widestLabel + IconWidth + ItemPadding * 2 + RoundingBuffer
        val compactWidth = widestLabel + CompactPadding * 2 + RoundingBuffer
        val gaps = gap * (options.size - 1)
        val layout = when {
            vertical || options.any { it.detail != null } -> ChoiceLayout.Vertical
            wide * options.size + gaps <= maxWidth -> ChoiceLayout.Row
            compactWidth * options.size + gaps <= maxWidth -> ChoiceLayout.CompactRow
            else -> ChoiceLayout.Vertical
        }
        if (layout != ChoiceLayout.Vertical) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                options.forEachIndexed { i, o ->
                    ChoiceButton(
                        o, o.value == selected, enabled, colors,
                        shapes = when {
                            options.size == 1 -> SinglePill
                            i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            i == options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier.focusRequester(requesters[i]).weight(1f).fillMaxHeight(),
                        onClick = { pick(o.value) },
                        compact = layout == ChoiceLayout.CompactRow,
                    )
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, o ->
                    ChoiceButton(
                        o, o.value == selected, enabled, colors,
                        shapes = verticalShapes(i, options.size),
                        modifier = Modifier.focusRequester(requesters[i]).fillMaxWidth(),
                        onClick = { pick(o.value) },
                        startAligned = true,
                    )
                }
            }
        }
    }
}

private val SinglePill = RoundedCornerShape(percent = 50).let { ToggleButtonShapes(shape = it, pressedShape = it, checkedShape = it) }

private fun verticalShapes(index: Int, count: Int): ToggleButtonShapes {
    val full = RoundedCornerShape(percent = 50)
    val outer = 28.dp
    val inner = 8.dp
    val pressedInner = 4.dp
    fun shape(innerSize: androidx.compose.ui.unit.Dp) = RoundedCornerShape(
        topStart = if (index == 0) outer else innerSize,
        topEnd = if (index == 0) outer else innerSize,
        bottomStart = if (index == count - 1) outer else innerSize,
        bottomEnd = if (index == count - 1) outer else innerSize,
    )
    return ToggleButtonShapes(shape = shape(inner), pressedShape = shape(pressedInner), checkedShape = full)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ChoiceButton(
    o: Choice<T>,
    checked: Boolean,
    enabled: Boolean,
    colors: androidx.compose.material3.ToggleButtonColors,
    shapes: ToggleButtonShapes,
    modifier: Modifier,
    onClick: () -> Unit,
    startAligned: Boolean = false,
    compact: Boolean = false,
) {
    val motion = MaterialTheme.motionScheme
    ToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        enabled = enabled,
        buttonSize = ToggleButtonSize.Medium,
        shapes = shapes,
        colors = colors,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (compact) CompactPadding else ItemPadding, vertical = 8.dp),
        modifier = modifier.focusRing(if (checked) shapes.checkedShape ?: shapes.shape else shapes.shape).heightIn(min = ToggleButtonSize.Medium.height),
    ) {
        // One icon slot: the check takes the option's icon's place, so the two never show at once.
        if (!compact) AnimatedContent(
            targetState = if (checked) Icons.Filled.Check else o.icon,
            transitionSpec = {
                (scaleIn(motion.fastSpatialSpec(), initialScale = 0.6f) + fadeIn(motion.fastEffectsSpec())) togetherWith
                    fadeOut(motion.fastEffectsSpec()) using SizeTransform(clip = false) { _, _ -> motion.fastSpatialSpec() }
            },
            label = "choiceIcon",
        ) { icon ->
            if (icon != null) {
                Row {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                }
            }
        }
        Column(
            horizontalAlignment = if (startAligned) Alignment.Start else Alignment.CenterHorizontally,
            modifier = if (startAligned) Modifier.weight(1f) else Modifier,
        ) {
            Text(
                o.label,
                style = MaterialTheme.typography.labelLarge,
                textAlign = if (startAligned) TextAlign.Start else TextAlign.Center,
                maxLines = if (startAligned) Int.MAX_VALUE else 1,
                softWrap = startAligned,
                overflow = if (startAligned) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
            if (o.detail != null) {
                Text(o.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}
