package com.phonelauncher.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.ui.res.stringResource
import com.phonelauncher.app.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.phonelauncher.core.model.Level
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** Spacing steps; every padding and gap in screens is one of these, [PageMargin] or [SegmentGap]. */
object Space {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp

    /** Inside a [BrickCard] and a [TaskProgress]. */
    val card: Dp = 20.dp
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ButtonLabel(text: String, icon: ImageVector?, busy: Boolean) {
    val h = Scale.Button
    if (busy) {
        LoadingIndicator(Modifier.size(ButtonDefaults.iconSizeFor(h)), color = LocalContentColor.current)
        Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(h)))
    } else if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(h)))
        Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(h)))
    }
    val style = ButtonDefaults.textStyleFor(h)
    Text(
        text,
        style = style,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = style.fontSize),
    )
}

/** The one filled button of a screen, for its main action: [Scale.Button] tall everywhere. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        contentPadding = ButtonDefaults.contentPaddingFor(Scale.Button),
        modifier = modifier.focusRing(ButtonDefaults.shape).heightIn(min = Scale.Button),
    ) { ProvideTextStyle(ButtonDefaults.textStyleFor(Scale.Button)) { content() } }
}

@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, busy: Boolean = false) =
    MainButton(onClick, modifier, enabled) { ButtonLabel(text, icon, busy) }

/** Every other action on a page, in a sheet or on a card: a tonal button as tall as [MainButton]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val tinted = LocalActionContainer.current
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        colors = when {
            destructive -> destructiveContainer().let { ButtonDefaults.filledTonalButtonColors(containerColor = it.container, contentColor = it.content) }
            tinted != null -> ButtonDefaults.filledTonalButtonColors(containerColor = tinted, contentColor = LocalContentColor.current)
            else -> ButtonDefaults.filledTonalButtonColors()
        },
        contentPadding = ButtonDefaults.contentPaddingFor(Scale.Button),
        modifier = modifier.focusRing(ButtonDefaults.shape).heightIn(min = Scale.Button),
    ) { ProvideTextStyle(ButtonDefaults.textStyleFor(Scale.Button)) { content() } }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    busy: Boolean = false,
) = SecondaryButton(onClick, modifier, enabled, destructive) { ButtonLabel(text, icon, busy) }

/** The tonal button at the end of a row: [Scale.RowButton] tall, its label never wraps. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RowButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tinted = LocalActionContainer.current
    RingedControl(ButtonDefaults.shape, modifier) { m ->
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            colors = if (tinted != null) ButtonDefaults.filledTonalButtonColors(containerColor = tinted, contentColor = LocalContentColor.current) else ButtonDefaults.filledTonalButtonColors(),
            modifier = m.heightIn(min = Scale.RowButton),
        ) { Text(text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
    }
}

/** The buttons of a [BrickDialog]; text buttons appear nowhere else. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DialogButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, destructive: Boolean = false) {
    RingedControl(ButtonDefaults.shape, modifier) { m ->
        TextButton(
            onClick = onClick,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = destructiveContent()) else ButtonDefaults.textButtonColors(contentColor = LauncherColors.accentText),
            modifier = m.heightIn(min = Scale.RowButton),
        ) { Text(text) }
    }
}

/** A floating main action; it counts as the screen's [MainButton]. [text] is its label for screen readers too, expanded or not. */
@Composable
fun MainFab(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = true,
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        expanded = expanded,
        icon = { Icon(icon, contentDescription = null) },
        text = { Text(text) },
        modifier = modifier.focusRing(FloatingActionButtonDefaults.extendedFabShape).semantics { contentDescription = text },
    )
}

/** Where an icon action sits decides its container color, so the round container always shows. */
enum class IconPlace {
    /** On the page color: app bars, page content, floating over a list. */
    Page,

    /** On a row, card, sheet or dialog. */
    Segment,
}

/** Set by a tinted [BrickCard], so a Segment icon action on it still stands out from the card. */
private val LocalActionContainer = staticCompositionLocalOf<Color?> { null }

@Composable
private fun tonalColors(place: IconPlace): IconButtonColors =
    if (place == IconPlace.Page) {
        // Pixel Settings' round back button: the highest container, which stands off the page in every theme.
        IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)
    } else {
        val tinted = LocalActionContainer.current
        if (tinted == null) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.filledTonalIconButtonColors(containerColor = tinted, contentColor = LocalContentColor.current)
    }

/** Every icon-only action: a round tonal container, like [BackButton]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    place: IconPlace = IconPlace.Page,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
) {
    val colors = tonalColors(place)
    RingedControl(CircleShape, modifier) { m ->
        FilledTonalIconButton(onClick = onClick, enabled = enabled, shapes = IconButtonDefaults.shapes(), colors = colors, modifier = m) {
            Icon(icon, label, tint = if (tint == Color.Unspecified) LocalContentColor.current else tint)
        }
    }
}

/** An [IconAction] showing a picture instead of an icon, such as the account's head. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IconAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    place: IconPlace = IconPlace.Page,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = tonalColors(place)
    RingedControl(CircleShape, modifier) { m ->
        FilledTonalIconButton(
            onClick = onClick,
            enabled = enabled,
            shapes = IconButtonDefaults.shapes(),
            colors = colors,
            modifier = m.semantics { contentDescription = label },
            content = content,
        )
    }
}

/** An [IconAction] with a Google-style circular edit pencil badge overlapping its bottom-right rim. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EditableIconAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    place: IconPlace = IconPlace.Page,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val cutout = if (place == IconPlace.Page) LauncherSurfaces.page else LauncherSurfaces.segment
    Box(
        modifier = modifier.defaultMinSize(minWidth = Scale.ToolbarIcon, minHeight = Scale.ToolbarIcon),
        contentAlignment = Alignment.Center,
    ) {
        val colors = tonalColors(place)
        RingedControl(CircleShape, Modifier) { m ->
            FilledTonalIconButton(
                onClick = onClick,
                enabled = enabled,
                shapes = IconButtonDefaults.shapes(),
                colors = colors,
                modifier = m.semantics { contentDescription = label },
                content = content,
            )
        }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.5.dp, cutout),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 1.dp, bottom = 1.dp)
                .size(18.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

/** An icon action that stays on or off; filled with the accent color when on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IconToggle(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    place: IconPlace = IconPlace.Page,
    enabled: Boolean = true,
    checkedIcon: ImageVector = icon,
    /** Replaces the off-state colors, also when [enabled] is false, for a status shown in the same button as an action. */
    container: Color = Color.Unspecified,
    content: Color = Color.Unspecified,
) {
    val base = tonalColors(place)
    val off = if (container.isSpecified) container else base.containerColor
    val shapes = IconButtonDefaults.toggleableShapes()
    val toggleColors = if (content.isSpecified) {
        IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = off,
            contentColor = content,
            disabledContainerColor = off,
            disabledContentColor = content,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        )
    } else {
        IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = off,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        )
    }
    RingedControl(if (checked) shapes.checkedShape ?: shapes.shape else shapes.shape, modifier) { m ->
    FilledTonalIconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        shapes = shapes,
        colors = toggleColors,
        modifier = m,
    ) { Icon(if (checked) checkedIcon else icon, label) }
    }
}

/**
 * An icon with no container of its own, only where the element around it already is the container:
 * the end of a text field, a floating toolbar, a selection bar, a photo viewer's overlay.
 */
@Composable
fun InlineIcon(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Color.Unspecified) {
    RingedControl(CircleShape, modifier) { m ->
        IconButton(onClick = onClick, enabled = enabled, modifier = m) {
            Icon(icon, label, tint = if (tint == Color.Unspecified) LocalContentColor.current else tint)
        }
    }
}

/** An icon button inside a floating toolbar, [Scale.ToolbarIcon] square, with no container of its own. */
@Composable
fun ToolbarIcon(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    InlineIcon(icon, label, onClick, modifier.size(Scale.ToolbarIcon), enabled)
}

/**
 * The main action with a menu beside it, [Scale.Button] tall: the first button acts, the chevron opens [entries].
 * [fill] stretches the first button over the row; without it the button sizes to its label.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainSplitButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    menuLabel: String,
    entries: List<MenuEntry>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    menuEnabled: Boolean = enabled,
    busy: Boolean = false,
    fill: Boolean = false,
) {
    val h = Scale.Button
    var menu by remember { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (menu) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "splitChevron")
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(SplitButtonDefaults.Spacing)) {
        SplitButtonDefaults.LeadingButton(
            onClick = onClick,
            enabled = enabled,
            shapes = SplitButtonDefaults.leadingButtonShapesFor(h),
            contentPadding = SplitButtonDefaults.leadingButtonContentPaddingFor(h),
            modifier = (if (fill) Modifier.weight(1f) else Modifier).focusRing(SplitButtonDefaults.leadingButtonShapesFor(h).shape).heightIn(min = h),
        ) {
            if (busy) LoadingIndicator(Modifier.size(SplitButtonDefaults.leadingButtonIconSizeFor(h)), color = LocalContentColor.current)
            else Icon(icon, null, Modifier.size(SplitButtonDefaults.leadingButtonIconSizeFor(h)))
            Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(h)))
            Text(text, style = ButtonDefaults.textStyleFor(h), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            SplitButtonDefaults.TrailingButton(
                checked = menu,
                onCheckedChange = { menu = it },
                enabled = menuEnabled,
                shapes = SplitButtonDefaults.trailingButtonShapesFor(h),
                contentPadding = SplitButtonDefaults.trailingButtonContentPaddingFor(h),
                modifier = Modifier.focusRing(SplitButtonDefaults.trailingButtonShapesFor(h).let { if (menu) it.checkedShape ?: it.shape else it.shape })
                    .fillMaxHeight().heightIn(min = h).semantics { contentDescription = menuLabel },
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(SplitButtonDefaults.trailingButtonIconSizeFor(h)).graphicsLayer { rotationZ = rotation })
            }
            ExpressiveMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                entries = entries.map { e -> MenuEntry(e.text, e.icon, e.selected) { menu = false; e.onClick() } },
            )
        }
    }
}

/** The bar pinned under a page: one row of buttons at [Scale.BottomBar], above the launch card and the navigation bar. */
@Composable
fun BottomActionBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = LauncherSurfaces.page) {
        Column(
            modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(bottom = LocalLaunchCardHeight.current)
                .padding(horizontal = PageMargin, vertical = Space.m),
            content = content,
        )
    }
}

/** The color role of a [BrickCard]. */
enum class Tone { Neutral, Accent, Info, Warning, Broken, Error }

data class ToneColors(val container: Color, val content: Color)

@Composable
fun toneColors(tone: Tone): ToneColors {
    val c = MaterialTheme.colorScheme
    return when (tone) {
        Tone.Neutral -> ToneColors(LauncherSurfaces.segment, c.onSurface)
        Tone.Accent -> ToneColors(c.primaryContainer, c.onPrimaryContainer)
        Tone.Info -> ToneColors(c.secondaryContainer, c.onSecondaryContainer)
        Tone.Warning -> warningCardColors().let { ToneColors(it.container, it.content) }
        Tone.Broken -> levelColors(Level.BROKEN).let { ToneColors(it.container, it.content) }
        Tone.Error -> destructiveContainer().let { ToneColors(it.container, it.content) }
    }
}

/** The one card: 28 dp corners, 20 dp inside, colored by [tone]. Lists use rows, not cards. */
@Composable
fun BrickCard(
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = Space.card,
    shadowElevation: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = toneColors(tone)
    val action = if (tone == Tone.Neutral) null else colors.content.copy(alpha = 0.12f).compositeOver(colors.container)
    val inner: @Composable () -> Unit = {
        CompositionLocalProvider(LocalActionContainer provides action) {
            Column(Modifier.padding(contentPadding), verticalArrangement = Arrangement.spacedBy(Space.m), content = content)
        }
    }
    if (onClick == null) {
        Surface(color = colors.container, contentColor = colors.content, shape = MaterialTheme.shapes.extraLarge, shadowElevation = shadowElevation, modifier = modifier.fillMaxWidth(), content = inner)
    } else {
        Surface(onClick = onClick, color = colors.container, contentColor = colors.content, shape = MaterialTheme.shapes.extraLarge, shadowElevation = shadowElevation, modifier = modifier.focusRing(MaterialTheme.shapes.extraLarge).fillMaxWidth(), content = inner)
    }
}

/** A card that tells something: an icon, a title, a line of text and its actions underneath. */
@Composable
fun NoticeCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    tone: Tone = Tone.Info,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    BrickCard(modifier, tone) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            Icon(icon, contentDescription = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (actions != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s, androidx.compose.ui.Alignment.End), content = actions)
        }
    }
}

/** The one chip: a tonal filter chip with a check when selected; [warning] tints its icon red. */
@Composable
fun BrickChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    iconLabel: String? = null,
    trailingIcon: ImageVector? = null,
    warning: Boolean = false,
    place: IconPlace = IconPlace.Page,
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = if (place == IconPlace.Page) LauncherSurfaces.segment else MaterialTheme.colorScheme.surfaceContainerHighest,
        iconColor = if (warning) destructiveContent() else Color.Unspecified,
    )
    RingedControl(FilterChipDefaults.shape, modifier) { m ->
        FilterChip(
            colors = chipColors,
            border = null,
            selected = selected,
            onClick = onClick,
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            enabled = enabled,
            leadingIcon = when {
                selected -> { { Icon(Icons.Filled.Check, contentDescription = iconLabel, modifier = Modifier.size(FilterChipDefaults.IconSize)) } }
                icon != null -> { { Icon(icon, contentDescription = iconLabel, modifier = Modifier.size(FilterChipDefaults.IconSize)) } }
                else -> null
            },
            trailingIcon = trailingIcon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) } },
            modifier = m.heightIn(min = Scale.Chip).widthIn(max = Scale.ChipMaxWidth),
        )
    }
}

/** The one dialog: a title, its content and [DialogButton]s. */
@Composable
fun BrickDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: ImageVector? = null,
    properties: DialogProperties = DialogProperties(),
    text: (@Composable () -> Unit)? = null,
) {
    // The dialog's buttons sit in separate slots, so each slot draws its own focus ring. A controller starts on the
    // dismiss button, so a stray A press never confirms a delete. No slot belongs to the page's focus screen, which
    // would otherwise record a spot in the dialog's window as the page's last focus.
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            GamepadDialogKeys()
            FocusRingHost {
                if (dismissButton == null) FocusScreen(active = true) { confirmButton() }
                else CompositionLocalProvider(LocalFocusScreen provides null) { confirmButton() }
            }
        },
        dismissButton = dismissButton?.let { dismiss -> { FocusRingHost { FocusScreen(active = true) { dismiss() } } } },
        icon = icon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(title) },
        text = text?.let { body -> { FocusRingHost { CompositionLocalProvider(LocalFocusScreen provides null) { body() } } } },
        properties = properties,
        // Centered in its window, the dialog rises by half the keyboard's height, which keeps it clear of the keyboard.
        modifier = modifier.padding(bottom = padKeyboardInset()),
    )
}

private val LocalHideSheet = staticCompositionLocalOf<() -> Unit> { {} }
private val LocalHideAndRun = staticCompositionLocalOf<(() -> Unit) -> Unit> { { it() } }

/** Inside a [BrickSheet]: slides the sheet away, then dismisses it. */
@Composable
fun rememberHideSheet(): () -> Unit = LocalHideSheet.current

/** Inside a [BrickSheet]: slides the sheet away, then runs [action] at most once and dismisses it. */
@Composable
fun rememberHideAndRun(): (() -> Unit) -> Unit = LocalHideAndRun.current

/** The one bottom sheet: page margins, an optional title, scrolls when taller than the screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrickSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    skipPartiallyExpanded: Boolean = true,
    scrollable: Boolean = true,
    dismissible: Boolean = true,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(Space.m),
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentDismissible by rememberUpdatedState(dismissible)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = skipPartiallyExpanded,
        confirmValueChange = { currentDismissible || it != SheetValue.Hidden },
    )
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismissRequest)
    var hiding by remember { mutableStateOf(false) }
    val hideAndRun: (() -> Unit) -> Unit = remember(sheetState, scope) {
        { action ->
            if (!hiding && currentDismissible) {
                hiding = true
                // Slide out before running the action so removing state doesn't pop the sheet away.
                // A drag can cancel hide() halfway; only a sheet that really went away runs and dismisses.
                scope.launch { sheetState.hide() }.invokeOnCompletion {
                    hiding = false
                    if (!sheetState.isVisible) {
                        action()
                        dismiss()
                    }
                }
            }
        }
    }
    val hide: () -> Unit = remember(hideAndRun) { { hideAndRun {} } }
    val short = shortWindow()
    ModalBottomSheet(
        onDismissRequest = { if (currentDismissible) onDismissRequest() },
        sheetState = sheetState,
        modifier = modifier.statusBarsPadding(),
        sheetGesturesEnabled = dismissible,
        containerColor = LauncherSurfaces.page,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = dismissible, shouldDismissOnClickOutside = dismissible),
    ) {
        GamepadDialogKeys()
        CompositionLocalProvider(LocalHideSheet provides hide, LocalHideAndRun provides hideAndRun) {
            FocusRingHost { FocusScreen(active = true) {
            Column(
                Modifier
                    .imePadding()
                    .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(horizontal = PageMargin)
                    .padding(bottom = (if (short) Space.m else Space.xl) + padKeyboardInset()),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
                Column(verticalArrangement = verticalArrangement, content = content)
            }
            } }
        }
    }
}

/**
 * A long task over the whole screen: a dimmed, blocking sheet with wavy progress (indeterminate when
 * [progress] is null), a step line and Cancel. Outside taps and swipes never close it. Back closes it and runs
 * [onBack] only when [onBack] is set, for work that keeps going after the page is left.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TaskProgressSheet(
    title: String,
    step: String?,
    progress: Float?,
    onCancel: (() -> Unit)?,
    announceStep: Boolean = true,
    onBack: (() -> Unit)? = null,
) {
    val currentOnBack by rememberUpdatedState(onBack)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { currentOnBack != null || it != SheetValue.Hidden },
    )
    ModalBottomSheet(
        onDismissRequest = { currentOnBack?.invoke() },
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        sheetGesturesEnabled = false,
        containerColor = LauncherSurfaces.page,
        scrimColor = Color.Black.copy(alpha = 0.6f),
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = onBack != null, shouldDismissOnClickOutside = false),
    ) {
        GamepadDialogKeys()
        FocusRingHost { FocusScreen(active = true) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = PageMargin)
                .padding(top = Space.l, bottom = Space.xl),
            verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            WavyProgress(progress)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    step.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).then(if (announceStep) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                )
                if (onCancel != null) {
                    SecondaryButton(stringResource(R.string.cancel), onCancel)
                }
            }
        }
        } }
    }
}

@Composable
private fun fieldColors(place: IconPlace = IconPlace.Page): TextFieldColors {
    val container = if (place == IconPlace.Page) LauncherSurfaces.segment else MaterialTheme.colorScheme.surfaceContainerHighest
    val error = MaterialTheme.colorScheme.error
    return TextFieldDefaults.colors(
        focusedContainerColor = container,
        unfocusedContainerColor = container,
        disabledContainerColor = container,
        errorContainerColor = error.copy(alpha = 0.12f).compositeOver(container),
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        errorIndicatorColor = Color.Transparent,
        focusedLabelColor = LauncherColors.accentText,
        focusedTrailingIconColor = LauncherColors.accentText,
        cursorColor = LauncherColors.accentText,
        errorCursorColor = error,
        errorTrailingIconColor = error,
    )
}

/** The field's trailing icon, or an error mark when [isError] and there is none. */
private fun trailingOrError(trailingIcon: (@Composable () -> Unit)?, isError: Boolean): (@Composable () -> Unit)? =
    trailingIcon ?: if (isError) {
        { Icon(Icons.Filled.Error, contentDescription = null) }
    } else {
        null
    }

/**
 * With a controller the field is one more stop: the D-pad moves on past it and A opens the controller keyboard, so
 * focus never gets stuck in the text. Arrow keys on a hardware keyboard still edit, apart from up and down in a one-line field.
 * Tab and Shift+Tab move focus out of any field, multi-line ones too.
 */
@Composable
private fun fieldKeys(singleLine: Boolean): Modifier {
    val focus = LocalFocusManager.current
    val ime = LocalSoftwareKeyboardController.current
    val pad = LocalPadField.current
    return Modifier.onPreviewKeyEvent { e ->
        val native = e.nativeKeyEvent
        val controller = GamepadKeys.fromController(native)
        val direction = when (e.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        when {
            e.key == Key.Tab && !e.isCtrlPressed -> {
                if (e.type == KeyEventType.KeyDown) focus.moveFocus(if (e.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                true
            }
            e.key == Key.DirectionCenter -> {
                if (e.type == KeyEventType.KeyUp && !(controller && pad?.show() == true)) ime?.show()
                true
            }
            direction == null -> false
            controller || (singleLine && (direction == FocusDirection.Up || direction == FocusDirection.Down)) -> {
                if (e.type == KeyEventType.KeyDown) focus.moveFocus(direction)
                true
            }
            else -> false
        }
    }
}

/** The ring and controller keys for a search bar's input field, which is not a [BrickField]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun searchFieldFocus(): Modifier = Modifier.focusRing(SearchBarDefaults.inputFieldShape).then(fieldKeys(singleLine = true))

/** A controller reaching a field doesn't pop the keyboard up over the page; A does. */
@Composable
private fun fieldKeyboard(options: KeyboardOptions): KeyboardOptions =
    if (GamepadKeys.navActive && LocalInputModeManager.current.inputMode == InputMode.Keyboard) options.copy(showKeyboardOnFocus = false) else options

/** The one text field: filled, no underline, 20 dp corners, on the segment color; `place = Segment` on a row or card. */
@Composable
fun BrickField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    textStyle: TextStyle = LocalTextStyle.current,
    place: IconPlace = IconPlace.Page,
) {
    PadKeyboardField(modifier) { TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.focusRing(MaterialTheme.shapes.largeIncreased).then(fieldKeys(singleLine)),
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        leadingIcon = leadingIcon,
        trailingIcon = trailingOrError(trailingIcon, isError),
        keyboardOptions = fieldKeyboard(keyboardOptions),
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        textStyle = textStyle,
        shape = MaterialTheme.shapes.largeIncreased,
        colors = fieldColors(place),
    ) }
}

@Composable
fun BrickField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    place: IconPlace = IconPlace.Page,
) {
    PadKeyboardField(modifier) { TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.focusRing(MaterialTheme.shapes.largeIncreased).then(fieldKeys(singleLine)),
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        isError = isError,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        leadingIcon = leadingIcon,
        trailingIcon = trailingOrError(trailingIcon, isError),
        keyboardOptions = fieldKeyboard(keyboardOptions),
        keyboardActions = keyboardActions,
        shape = MaterialTheme.shapes.largeIncreased,
        colors = fieldColors(place),
    ) }
}
