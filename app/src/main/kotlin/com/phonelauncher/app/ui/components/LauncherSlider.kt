package com.phonelauncher.app.ui.components

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/**
 * A slider TalkBack reads as [name] with [valueText] as its value. The thumb is 48 dp tall, since
 * the slider's node takes the thumb's height and the stock 44 dp is under the touch target size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LauncherSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    name: String,
    valueText: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyStep: Float = 0f,
) {
    val source = remember { MutableInteractionSource() }
    val focus = LocalFocusManager.current
    val state = remember(valueRange) { SliderState(value, 0, valueRange) }
    state.value = value
    Slider(
        state = state,
        enabled = enabled,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        interactionSource = source,
        thumb = { SliderDefaults.Thumb(interactionSource = source, thumbSize = DpSize(4.dp, 48.dp)) },
        // The slider takes all four arrows; up and down move on so a controller can leave it.
        // A locked slider still takes the drag, so it doesn't fall through to the tab pager and switch tabs.
        modifier = modifier
            .then(if (enabled) Modifier else Modifier.pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume() } })
            .focusRing(CircleShape)
            .onPreviewKeyEvent {
                when (it.key) {
                    Key.DirectionUp -> {
                        if (it.type == KeyEventType.KeyDown) focus.moveFocus(FocusDirection.Up)
                        true
                    }
                    Key.DirectionDown -> {
                        if (it.type == KeyEventType.KeyDown) focus.moveFocus(FocusDirection.Down)
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (keyStep <= 0f || !enabled) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyDown) {
                            val delta = if (it.key == Key.DirectionRight) keyStep else -keyStep
                            val next = (value + delta).coerceIn(valueRange)
                            if (next != value) {
                                onValueChange(next)
                                onValueChangeFinished()
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
            .semantics {
            contentDescription = name
            stateDescription = valueText
        },
    )
}
