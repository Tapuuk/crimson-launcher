package com.phonelauncher.app.ui.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LocalReduceMotion

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

object SharedKeys {
    fun instance(id: String) = "instance-$id"
    fun instanceIcon(id: String) = "instance-icon-$id"
    fun instanceTitle(id: String) = "instance-title-$id"
    fun mod(projectId: String) = "mod-$projectId"
    fun session(dir: String) = "session-$dir"
    const val PLAY_BAR = "play-bar"
    const val PLAY_BUTTON = "play-button"
}

/**
 * True once the screen's own navigation transition has finished, or when it has none. Heavy content waits for it.
 * It stays true while the screen leaves (exit or predictive back), so the content isn't swapped back out mid-gesture.
 */
@Composable
fun rememberNavSettled(): Boolean {
    val scope = LocalNavAnimatedScope.current ?: return true
    val transition = scope.transition
    val settled = remember(transition) { mutableStateOf(false) }
    val now = transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
    if (now && !settled.value) SideEffect { settled.value = true }
    return settled.value || now
}

@Composable
private fun spatialBounds(): BoundsTransform {
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.geometry.Rect>()
    return BoundsTransform { _, _ -> spec }
}

/**
 * Container transform between screens: the bounds morph from one screen's element to the other's while the
 * content of each stays at its own size and is revealed, so a page isn't remeasured on every frame. A no-op
 * outside navigation or with animations turned off.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedContainer(key: String, shape: Shape = RoundedCornerShape(28.dp)): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    if (LocalReduceMotion.current) return this
    val bounds = spatialBounds()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    return with(shared) {
        this@sharedContainer.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            enter = fadeIn(effects),
            exit = fadeOut(effects),
            boundsTransform = bounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.None, Alignment.TopStart),
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/** An element that looks the same on both screens, like an icon, moving from one place to the other. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedPart(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    if (LocalReduceMotion.current) return this
    val bounds = spatialBounds()
    return with(shared) {
        this@sharedPart.sharedElement(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            boundsTransform = bounds,
            zIndexInOverlay = 1f,
        )
    }
}

/** An element whose look differs between the screens, like a title in another size: it scales to the new bounds while the two crossfade. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedText(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    if (LocalReduceMotion.current) return this
    val bounds = spatialBounds()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return with(shared) {
        this@sharedText.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            enter = fadeIn(effects),
            exit = fadeOut(effects),
            boundsTransform = bounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.CenterStart),
            zIndexInOverlay = 1f,
        )
    }
}

/** A bar whose contents differ between the screens, like the floating play bar: it keeps its place and reshapes, so it doesn't fade out and in. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedBar(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    if (LocalReduceMotion.current) return this
    val bounds = spatialBounds()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return with(shared) {
        this@sharedBar.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = animated,
            enter = fadeIn(effects),
            exit = fadeOut(effects),
            boundsTransform = bounds,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            zIndexInOverlay = 2f,
        )
    }
}
