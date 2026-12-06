package com.phonelauncher.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.text.levelIcon
import com.phonelauncher.app.ui.theme.CrimsonOnRed
import com.phonelauncher.app.ui.theme.CrimsonOnRedContainer
import com.phonelauncher.app.ui.theme.CrimsonOnWarningAccent
import com.phonelauncher.app.ui.theme.CrimsonOnWarningContainer
import com.phonelauncher.app.ui.theme.CrimsonRed
import com.phonelauncher.app.ui.theme.CrimsonRedContainer
import com.phonelauncher.app.ui.theme.CrimsonRedText
import com.phonelauncher.app.ui.theme.CrimsonWarningAccent
import com.phonelauncher.app.ui.theme.CrimsonWarningContainer
import com.phonelauncher.app.ui.theme.LocalCrimson
import com.phonelauncher.app.ui.text.levelLabel
import com.phonelauncher.core.model.Level

data class LevelColors(val container: Color, val content: Color)

/**
 * The one verdict-to-color mapping, used by every badge and chip. A warning is bright amber on dark pages so it reads
 * as clearly as the red does at badge size; won't work is the error role, which Crimson makes orange, so there it is a
 * fixed red and the warning a yellow amber. Large warning cards use [warningCardColors] instead.
 */
@Composable
fun levelColors(level: Level): LevelColors {
    val c = MaterialTheme.colorScheme
    val dark = c.surface.luminance() < 0.5f
    val crimson = LocalCrimson.current
    val target = when (level) {
        Level.WORKS -> LevelColors(c.tertiary, c.onTertiary)
        Level.RISKY -> when {
            crimson -> LevelColors(CrimsonWarningAccent, CrimsonOnWarningAccent)
            dark -> LevelColors(AmberBright, AmberBrightOn)
            else -> LevelColors(AmberCardLight, AmberCardDark)
        }
        Level.BROKEN -> if (crimson) LevelColors(CrimsonRed, CrimsonOnRed) else LevelColors(c.error, c.onError)
        Level.UNKNOWN -> LevelColors(c.secondaryContainer, c.onSecondaryContainer)
    }
    return animated(target)
}

/** The softer pair for a large warning card: brown and cream, or in Crimson a dark amber with pale yellow. */
@Composable
fun warningCardColors(): LevelColors = animated(
    when {
        LocalCrimson.current -> LevelColors(CrimsonWarningContainer, CrimsonOnWarningContainer)
        MaterialTheme.colorScheme.surface.luminance() < 0.5f -> LevelColors(AmberCardDark, AmberCardLight)
        else -> LevelColors(AmberCardLight, AmberCardDark)
    },
)

/** Fixed colors fade with the theme instead of jumping while the scheme around them fades. */
@Composable
private fun animated(target: LevelColors): LevelColors {
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val container by animateColorAsState(target.container, spec, label = "levelContainer")
    val content by animateColorAsState(target.content, spec, label = "levelContent")
    return LevelColors(container, content)
}

/** Text and icons of a destructive action: the error role, or red in Crimson where error is orange. */
@Composable
internal fun destructiveContent(): Color = if (LocalCrimson.current) CrimsonRedText else MaterialTheme.colorScheme.error

/** The container of a destructive button: the error container, or a red one in Crimson. */
@Composable
internal fun destructiveContainer(): LevelColors = if (LocalCrimson.current) {
    LevelColors(CrimsonRedContainer, CrimsonOnRedContainer)
} else {
    LevelColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
}

private val AmberBright = Color(0xFFFFB95C)
private val AmberBrightOn = Color(0xFF2B1700)
private val AmberCardDark = Color(0xFF5C2A00)
private val AmberCardLight = Color(0xFFFFDCC2)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeSunny: Shape by lazy { MaterialShapes.Sunny.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeSoftBurst: Shape by lazy { MaterialShapes.SoftBurst.toCachedShape() }
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ShapeCookie12: Shape by lazy { MaterialShapes.Cookie12Sided.toCachedShape() }

/** The shape behind a verdict mark. Only problems get one: a mod that works, or isn't known to, shows nothing. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun levelPolygon(level: Level) = when (level) {
    Level.RISKY -> MaterialShapes.Sunny
    Level.BROKEN -> MaterialShapes.SoftBurst
    Level.WORKS, Level.UNKNOWN -> null
}

private fun levelShape(level: Level): Shape? = when (level) {
    Level.RISKY -> ShapeSunny
    Level.BROKEN -> ShapeSoftBurst
    Level.WORKS, Level.UNKNOWN -> null
}

/**
 * Level icon with a word; animates when the verdict changes (e.g. after a deep scan). The compact
 * form is a shape badge whose outline differs per level, so the level reads without color too.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VerdictBadge(level: Level, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (levelShape(level) == null) return
    val colors = levelColors(level)
    val motion = MaterialTheme.motionScheme
    val container by animateColorAsState(colors.container, motion.defaultEffectsSpec(), label = "badge")
    val label = levelLabel(level)
    if (compact) {
        AnimatedContent(
            targetState = level,
            transitionSpec = { (scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec())) togetherWith fadeOut(motion.fastEffectsSpec()) },
            label = "badgeLevel",
            modifier = modifier.semantics { contentDescription = label },
        ) { l ->
            Surface(color = container, contentColor = colors.content, shape = levelShape(l) ?: levelShape(level)!!, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(levelIcon(l), contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
        }
        return
    }
    Surface(
        color = container,
        contentColor = colors.content,
        shape = CircleShape,
        modifier = modifier.semantics { contentDescription = label },
    ) {
        AnimatedContent(
            targetState = level,
            transitionSpec = {
                (scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec())) togetherWith fadeOut(motion.fastEffectsSpec()) using
                    SizeTransform(clip = false) { _, _ -> motion.fastSpatialSpec() }
            },
            label = "badgeLevel",
        ) { l ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Icon(levelIcon(l), contentDescription = null, tint = colors.content, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(levelLabel(l), style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
    }
}

/** A list row's verdict mark: the level's icon on its shape, small. Nothing unless the level is a problem. */
@Composable
fun VerdictMark(level: Level, modifier: Modifier = Modifier) {
    val shape = levelShape(level) ?: return
    val colors = levelColors(level)
    val label = levelLabel(level)
    Surface(
        color = colors.container,
        contentColor = colors.content,
        shape = shape,
        modifier = modifier.size(20.dp).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(levelIcon(level), contentDescription = null, modifier = Modifier.size(13.dp))
        }
    }
}

/** The small info button at the end of a section header; it opens the explanation sheet. */
@Composable
fun InfoButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    RingedControl(CircleShape, modifier) { m ->
        IconButton(onClick, m) {
            Icon(Icons.Outlined.Info, stringResource(R.string.why), tint = LauncherColors.accentText)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhySheet(title: String, reasons: List<String>, onDismiss: () -> Unit, footer: String? = null) {
    BrickSheet(onDismiss, title = title) {
        // Each paragraph takes focus, so the D-pad scrolls a long sheet a paragraph at a time.
        val shape = MaterialTheme.shapes.small
        reasons.forEach { r ->
            Row(Modifier.focusRing(shape).focusable(), verticalAlignment = Alignment.Top) {
                Text("•", style = MaterialTheme.typography.bodyLarge, color = LauncherColors.accentText, modifier = Modifier.clearAndSetSemantics {})
                Spacer(Modifier.size(Space.m))
                Text(r, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.focusRing(shape).focusable(),
            )
        }
    }
}

/** A long task: wavy progress (indeterminate when [progress] is null), a step line and Cancel. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TaskProgress(title: String, step: String?, progress: Float?, onCancel: (() -> Unit)?, modifier: Modifier = Modifier) {
    Surface(color = LauncherSurfaces.segment, shape = MaterialTheme.shapes.extraLarge, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.card), verticalArrangement = Arrangement.spacedBy(Space.l)) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
            WavyProgress(progress)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    step.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (onCancel != null) {
                    SecondaryButton(stringResource(R.string.cancel), onCancel)
                }
            }
        }
    }
}

/** Full-width wavy progress bar, indeterminate when [progress] is null. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WavyProgress(progress: Float?, modifier: Modifier = Modifier) {
    val stroke = Stroke(width = with(LocalDensity.current) { 6.dp.toPx() }, cap = StrokeCap.Round)
    if (progress == null) {
        LinearWavyProgressIndicator(modifier.fillMaxWidth().height(14.dp), stroke = stroke, trackStroke = stroke)
    } else {
        val shown by animateFloatAsState(progress.coerceIn(0f, 1f), MaterialTheme.motionScheme.defaultEffectsSpec(), label = "taskProgress")
        LinearWavyProgressIndicator(progress = { shown.coerceIn(0f, 1f) }, modifier = modifier.fillMaxWidth().height(14.dp), stroke = stroke, trackStroke = stroke)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingBox(modifier: Modifier = Modifier, label: String? = null) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
            ContainedLoadingIndicator(Modifier.size(72.dp))
            if (label != null) Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    // Centered when it fits, scrollable when the window is too short for it.
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically),
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(Space.xxl)
                .widthIn(max = 420.dp),
        ) {
            IconBadge(
                icon,
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = ShapeCookie12,
                size = 112.dp,
            )
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
            Text(body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                MainButton(actionLabel, onAction)
            }
            footer?.invoke()
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    EmptyState(
        icon = Icons.AutoMirrored.Filled.HelpOutline,
        title = stringResource(R.string.error_title),
        body = message,
        actionLabel = stringResource(R.string.try_again),
        onAction = onRetry,
        modifier = modifier,
    )
}

/**
 * An install failure in plain words: the cause as the body, [details] (where it stopped, how far it got) under it, then
 * Try again, Show log and Copy log.
 */
@Composable
fun InstallErrorState(
    cause: String,
    details: List<String>,
    onRetry: () -> Unit,
    onShowLog: () -> Unit,
    onCopyLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    EmptyState(
        icon = Icons.AutoMirrored.Filled.HelpOutline,
        title = stringResource(R.string.error_title),
        body = cause,
        actionLabel = stringResource(R.string.try_again),
        onAction = onRetry,
        modifier = modifier,
        footer = {
            details.forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                SecondaryButton(stringResource(R.string.install_fail_show_log), onShowLog, Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.install_fail_copy_log), onCopyLog, Modifier.weight(1f))
            }
        },
    )
}

/** Shown instead of a download when no account may fetch the game's files. [onOffline] runs the offline button; it falls back to [onSignIn]. */
@Composable
fun SignInToDownload(onSignIn: () -> Unit, modifier: Modifier = Modifier, offlineUnlocked: Boolean = false, onOffline: (() -> Unit)? = null) {
    EmptyState(
        icon = Icons.Filled.AccountCircle,
        title = stringResource(R.string.download_signin_title),
        body = stringResource(if (offlineUnlocked) R.string.download_signin_offline_body else R.string.download_signin_body),
        actionLabel = stringResource(R.string.sign_in),
        onAction = onSignIn,
        modifier = modifier,
        footer = if (offlineUnlocked) {
            { SecondaryButton(stringResource(R.string.offline_play), onOffline ?: onSignIn) }
        } else null,
    )
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) = GroupHeader(text, modifier)

