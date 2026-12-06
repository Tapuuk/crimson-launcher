package com.phonelauncher.app.ui.theme

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.phonelauncher.core.model.ThemeMode

/**
 * Surface roles for grouped pages, as Pixel Settings uses them: the page sits on surfaceContainer
 * and each list segment on surfaceBright.
 */
object LauncherSurfaces {
    val page: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
    val segment: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceBright
    val segmentPressed: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHigh
}

private val LocalAccentText = compositionLocalOf { Color.Unspecified }

/** Color for text that names a section or marks a value; the primary is too dark for that in Crimson. */
object LauncherColors {
    val accentText: Color
        @Composable @ReadOnlyComposable get() = LocalAccentText.current.takeIf { it.isSpecified } ?: MaterialTheme.colorScheme.primary
}

/** True under the Crimson theme, whose error roles are orange and so can't stand for "won't work". */
internal val LocalCrimson = staticCompositionLocalOf { false }

/** True when the system "Remove animations" setting is on (animator duration scale 0). */
val LocalReduceMotion = staticCompositionLocalOf { false }

private object NoMotionScheme : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
}

/** Calmer expressive springs than Material 3's defaults so UI transitions feel smooth instead of snappy/twitchy. */
private object LauncherMotionScheme : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.82f, stiffness = 360f)
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.85f, stiffness = 520f)
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.85f, stiffness = 200f)
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 600f)
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1000f)
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 300f)
}

/** Read again on every resume, since the setting can change while the app is in the background. */
@Composable
fun rememberSystemReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun read() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    var reduce by remember(resolver) { mutableStateOf(read()) }
    LifecycleResumeEffect(resolver) {
        reduce = read()
        onPauseOrDispose {}
    }
    return reduce
}

/** Status and navigation bar icons follow the app's own light or dark choice, not the system's. */
@Composable
private fun SystemBarIcons(dark: Boolean, page: Color) {
    val view = LocalView.current
    if (view.isInEditMode) return
    // enableEdgeToEdge's default picks the bar scrim from the system's night mode, so below
    // API 29 a Dark app under a light system kept a light navigation bar. The 3-button scrim
    // takes the page color so it doesn't sit as a white or grey band over a tinted page.
    LaunchedEffect(dark, page) {
        val activity = view.context as? ComponentActivity ?: return@LaunchedEffect
        val scrim = page.copy(alpha = 0.9f).toArgb()
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(scrim, scrim) { dark },
        )
    }
    // The activity isn't recreated on a theme change, so the XML window background no longer reloads.
    LaunchedEffect(page) {
        (view.context as? ComponentActivity)?.window?.setBackgroundDrawable(ColorDrawable(page.toArgb()))
    }
}

private fun lerpScheme(a: ColorScheme, b: ColorScheme, f: Float): ColorScheme = b.copy(
    primary = lerp(a.primary, b.primary, f),
    onPrimary = lerp(a.onPrimary, b.onPrimary, f),
    primaryContainer = lerp(a.primaryContainer, b.primaryContainer, f),
    onPrimaryContainer = lerp(a.onPrimaryContainer, b.onPrimaryContainer, f),
    inversePrimary = lerp(a.inversePrimary, b.inversePrimary, f),
    secondary = lerp(a.secondary, b.secondary, f),
    onSecondary = lerp(a.onSecondary, b.onSecondary, f),
    secondaryContainer = lerp(a.secondaryContainer, b.secondaryContainer, f),
    onSecondaryContainer = lerp(a.onSecondaryContainer, b.onSecondaryContainer, f),
    tertiary = lerp(a.tertiary, b.tertiary, f),
    onTertiary = lerp(a.onTertiary, b.onTertiary, f),
    tertiaryContainer = lerp(a.tertiaryContainer, b.tertiaryContainer, f),
    onTertiaryContainer = lerp(a.onTertiaryContainer, b.onTertiaryContainer, f),
    background = lerp(a.background, b.background, f),
    onBackground = lerp(a.onBackground, b.onBackground, f),
    surface = lerp(a.surface, b.surface, f),
    onSurface = lerp(a.onSurface, b.onSurface, f),
    surfaceVariant = lerp(a.surfaceVariant, b.surfaceVariant, f),
    onSurfaceVariant = lerp(a.onSurfaceVariant, b.onSurfaceVariant, f),
    surfaceTint = lerp(a.surfaceTint, b.surfaceTint, f),
    inverseSurface = lerp(a.inverseSurface, b.inverseSurface, f),
    inverseOnSurface = lerp(a.inverseOnSurface, b.inverseOnSurface, f),
    error = lerp(a.error, b.error, f),
    onError = lerp(a.onError, b.onError, f),
    errorContainer = lerp(a.errorContainer, b.errorContainer, f),
    onErrorContainer = lerp(a.onErrorContainer, b.onErrorContainer, f),
    outline = lerp(a.outline, b.outline, f),
    outlineVariant = lerp(a.outlineVariant, b.outlineVariant, f),
    scrim = lerp(a.scrim, b.scrim, f),
    surfaceBright = lerp(a.surfaceBright, b.surfaceBright, f),
    surfaceDim = lerp(a.surfaceDim, b.surfaceDim, f),
    surfaceContainer = lerp(a.surfaceContainer, b.surfaceContainer, f),
    surfaceContainerHigh = lerp(a.surfaceContainerHigh, b.surfaceContainerHigh, f),
    surfaceContainerHighest = lerp(a.surfaceContainerHighest, b.surfaceContainerHighest, f),
    surfaceContainerLow = lerp(a.surfaceContainerLow, b.surfaceContainerLow, f),
    surfaceContainerLowest = lerp(a.surfaceContainerLowest, b.surfaceContainerLowest, f),
    primaryFixed = lerp(a.primaryFixed, b.primaryFixed, f),
    primaryFixedDim = lerp(a.primaryFixedDim, b.primaryFixedDim, f),
    onPrimaryFixed = lerp(a.onPrimaryFixed, b.onPrimaryFixed, f),
    onPrimaryFixedVariant = lerp(a.onPrimaryFixedVariant, b.onPrimaryFixedVariant, f),
    secondaryFixed = lerp(a.secondaryFixed, b.secondaryFixed, f),
    secondaryFixedDim = lerp(a.secondaryFixedDim, b.secondaryFixedDim, f),
    onSecondaryFixed = lerp(a.onSecondaryFixed, b.onSecondaryFixed, f),
    onSecondaryFixedVariant = lerp(a.onSecondaryFixedVariant, b.onSecondaryFixedVariant, f),
    tertiaryFixed = lerp(a.tertiaryFixed, b.tertiaryFixed, f),
    tertiaryFixedDim = lerp(a.tertiaryFixedDim, b.tertiaryFixedDim, f),
    onTertiaryFixed = lerp(a.onTertiaryFixed, b.onTertiaryFixed, f),
    onTertiaryFixedVariant = lerp(a.onTertiaryFixedVariant, b.onTertiaryFixedVariant, f),
)

/** A rebuilt scheme with the same colours (a configuration change that moved no colour) must not restart the fade. */
private fun sameColors(a: ColorScheme, b: ColorScheme) =
    a.primary == b.primary && a.primaryContainer == b.primaryContainer &&
        a.secondary == b.secondary && a.secondaryContainer == b.secondaryContainer &&
        a.tertiary == b.tertiary && a.tertiaryContainer == b.tertiaryContainer &&
        a.error == b.error && a.errorContainer == b.errorContainer &&
        a.surface == b.surface && a.surfaceContainer == b.surfaceContainer && a.surfaceBright == b.surfaceBright &&
        a.surfaceContainerLow == b.surfaceContainerLow && a.surfaceContainerHigh == b.surfaceContainerHigh &&
        a.surfaceContainerHighest == b.surfaceContainerHighest && a.onSurface == b.onSurface && a.onSurfaceVariant == b.onSurfaceVariant

/**
 * Fades from the scheme on screen to [target] at the Screen tier: effects spec, slow. A new target that arrives
 * mid-fade starts from the colours shown at that moment, so nothing jumps.
 */
@Composable
private fun animatedScheme(target: ColorScheme): ColorScheme {
    val spec = remember { MotionScheme.expressive().slowEffectsSpec<Float>() }
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (sameColors(target, to)) {
            to = target
            // The restart cancelled the running fade; finish it from where it stands.
            if (progress.value < 1f) progress.animateTo(1f, spec)
            return@LaunchedEffect
        }
        from = lerpScheme(from, to, progress.value)
        to = target
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    return if (progress.value >= 1f) to else lerpScheme(from, to, progress.value)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LauncherTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    /** The Crimson dark theme: always dark, in the nylium colors. Overrides [themeMode] and [dynamicColor]. */
    crimson: Boolean = false,
    reduceMotion: Boolean = rememberSystemReduceMotion(),
    /** False until the saved theme is known, so the first real value snaps in instead of fading from the placeholder. */
    animate: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = crimson || when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    // A font change or a new wallpaper arrives as a configuration change with new resources.
    val configuration = LocalConfiguration.current
    val target = remember(dark, dynamicColor, crimson, configuration) {
        when {
            crimson -> CrimsonDark
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dark -> FallbackDark
            else -> FallbackLight
        }
    }
    val colors = if (reduceMotion || !animate) target else animatedScheme(target)
    val accentTarget = if (crimson) CrimsonAccentText else target.primary
    val accent = if (reduceMotion || !animate) accentTarget else {
        val spec = remember { MotionScheme.expressive().slowEffectsSpec<Color>() }
        animateColorAsState(accentTarget, spec, label = "accentText").value
    }
    val fonts = remember(configuration) { SystemFonts.read(context.resources) }
    val typography = remember(fonts) { launcherTypography(fonts) }
    SystemBarIcons(dark, target.surfaceContainer)
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion, LocalAccentText provides accent, LocalCrimson provides crimson) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = if (reduceMotion) NoMotionScheme else LauncherMotionScheme,
            shapes = LauncherShapes,
            typography = typography,
            content = content,
        )
    }
}
