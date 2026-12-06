package com.phonelauncher.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import kotlin.math.ceil
import com.phonelauncher.app.ui.theme.LocalReduceMotion

/** A shape between two MaterialShapes polygons; [progress] 0 is the start shape, 1 the end. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress.coerceIn(0f, 1f))
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

/**
 * The big Play button: a 9-sided cookie that squishes into a circle while pressed and
 * spins slowly with a loading indicator while the game starts.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 96.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduceMotion = LocalReduceMotion.current
    val motion = MaterialTheme.motionScheme
    val morph = remember { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Circle) }
    val progress by animateFloatAsState(if (pressed || busy) 1f else 0f, motion.fastSpatialSpec(), label = "playMorph")
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, motion.fastSpatialSpec(), label = "playScale")
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(busy, reduceMotion) {
        if (busy && !reduceMotion) {
            rotation.animateTo(rotation.value + 360f, infiniteRepeatable(tween(6_000, easing = LinearEasing), RepeatMode.Restart))
        } else if (reduceMotion) {
            rotation.snapTo(0f)
        } else if (rotation.value % 360f != 0f) {
            // Finish the turn forward instead of unwinding it backwards.
            rotation.animateTo(ceil(rotation.value / 360f) * 360f, motion.defaultSpatialSpec())
            rotation.snapTo(0f)
        }
    }
    val haptics = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onClick()
        },
        enabled = enabled && !busy,
        shape = MorphShape(morph, progress),
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f).compositeOver(MaterialTheme.colorScheme.surface),
        contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        interactionSource = interaction,
        modifier = modifier
            .size(size)
            .focusRing(MorphShape(morph, progress))
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = rotation.value
            }
            .semantics {
                contentDescription = label
                role = Role.Button
            },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.graphicsLayer { rotationZ = -rotation.value }) {
            if (busy) LoadingIndicator(Modifier.size(size * 0.55f), color = LocalContentColor.current)
            else Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(size * 0.5f))
        }
    }
}
