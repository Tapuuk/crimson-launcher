package com.phonelauncher.app.ui.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LocalReduceMotion

/**
 * The named transitions screens use, built from the theme's motion scheme so nothing picks its own spring.
 * Spatial specs move or reshape, effects specs fade. The element's size picks the tier: Small (56 dp or less)
 * uses the fast specs, Part (rows, cards, bars) the default ones, Screen (pages, steps) slow fades.
 * Read them in composition: a `transitionSpec` lambda isn't composable, so take the value before the call.
 */
object AppMotion {
    private val SequentialFadeOut = tween<Float>(durationMillis = 90, easing = FastOutLinearInEasing)
    private val SequentialFadeIn = tween<Float>(durationMillis = 190, delayMillis = 80, easing = LinearOutSlowInEasing)

    /**
     * Animates a [Dp] value while keeping every frame at or above [min].
     * Defaults to the critically damped effects spec so padding clearances do not overshoot.
     */
    @Composable
    fun animateNonNegativeDpAsState(
        targetValue: Dp,
        min: Dp = 0.dp,
        animationSpec: AnimationSpec<Dp> = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label: String = "nonNegativeDp",
    ): State<Dp> {
        val raw = animateDpAsState(
            targetValue = targetValue.coerceAtLeast(min),
            animationSpec = animationSpec,
            label = label,
        )
        return remember(raw, min) { derivedStateOf { raw.value.coerceAtLeast(min) } }
    }
    /** Part tier: a section opening downward under its header. */
    @Composable
    fun expandIn(): EnterTransition = with(MaterialTheme.motionScheme) {
        expandVertically(defaultSpatialSpec(), expandFrom = Alignment.Top) + fadeIn(defaultEffectsSpec())
    }

    @Composable
    fun collapseOut(): ExitTransition = with(MaterialTheme.motionScheme) {
        shrinkVertically(defaultSpatialSpec(), shrinkTowards = Alignment.Top) + fadeOut(defaultEffectsSpec())
    }

    /** Part tier: a bar or card rising from the bottom edge. */
    @Composable
    fun riseIn(): EnterTransition = with(MaterialTheme.motionScheme) {
        slideInVertically(defaultSpatialSpec()) { it } + fadeIn(defaultEffectsSpec())
    }

    @Composable
    fun sinkOut(): ExitTransition = with(MaterialTheme.motionScheme) {
        slideOutVertically(defaultSpatialSpec()) { it } + fadeOut(defaultEffectsSpec())
    }

    /** Small tier: a FAB, check or badge. */
    @Composable
    fun popIn(): EnterTransition = with(MaterialTheme.motionScheme) {
        scaleIn(fastSpatialSpec(), initialScale = 0.6f) + fadeIn(fastEffectsSpec())
    }

    @Composable
    fun popOut(): ExitTransition = with(MaterialTheme.motionScheme) {
        scaleOut(fastSpatialSpec(), targetScale = 0.6f) + fadeOut(fastEffectsSpec())
    }

    /** Screen tier: sibling pages side by side (tabs, wizard steps). [forward] is true when moving to a later page. */
    @Composable
    fun axisX(forward: Boolean): ContentTransform = with(MaterialTheme.motionScheme) {
        val dir = if (forward) 1 else -1
        val reduce = LocalReduceMotion.current
        ContentTransform(
            slideInHorizontally(defaultSpatialSpec()) { dir * it / 5 } + fadeIn(if (reduce) snap() else SequentialFadeIn),
            slideOutHorizontally(defaultSpatialSpec()) { -dir * it / 5 } + fadeOut(if (reduce) snap() else SequentialFadeOut),
            sizeTransform = SizeTransform(clip = false) { _, _ -> defaultSpatialSpec() },
        )
    }

    /** Screen or Part tier: one thing replaced by another in the same place (loading to content, button to progress). */
    @Composable
    fun fadeThrough(): ContentTransform = with(MaterialTheme.motionScheme) {
        val reduce = LocalReduceMotion.current
        ContentTransform(
            fadeIn(if (reduce) snap() else SequentialFadeIn) + scaleIn(defaultSpatialSpec(), initialScale = 0.96f),
            fadeOut(if (reduce) snap() else SequentialFadeOut),
            sizeTransform = SizeTransform(clip = false) { _, _ -> defaultSpatialSpec() },
        )
    }

    /** Like [fadeThrough] without the scale, for full-width bars whose edges must not move. */
    @Composable
    fun barFadeThrough(): ContentTransform = with(MaterialTheme.motionScheme) {
        val reduce = LocalReduceMotion.current
        ContentTransform(
            fadeIn(if (reduce) snap() else SequentialFadeIn),
            fadeOut(if (reduce) snap() else SequentialFadeOut),
            sizeTransform = SizeTransform(clip = false) { _, _ -> defaultSpatialSpec() },
        )
    }

    /** Part tier: a list row moving to another place, or appearing or leaving, slides and fades instead of jumping. */
    @Composable
    fun LazyItemScope.itemPlacement(): Modifier = with(MaterialTheme.motionScheme) {
        Modifier.animateItem(defaultEffectsSpec(), defaultSpatialSpec(), defaultEffectsSpec())
    }
}
