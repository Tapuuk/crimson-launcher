package com.phonelauncher.app.ui.components

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.KeyboardCapslock
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.flow.first

private val KeyGap = 4.dp

/**
 * The controller keyboard: the Xbox keyboard's grid and buttons (see [PadKeyboardModel]) in the launcher's colors,
 * with the focus ring on the selected key. Keys can also be tapped. [onEdit] gets what each press types or does.
 */
@Composable
fun PadKeyboard(model: PadKeyboardModel, onEdit: (PadEdit) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val keyHeight = if (compact) Scale.KeyCompact else Scale.Key
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.widthIn(max = Scale.KeyboardMaxWidth).fillMaxWidth().testTag(PAD_KEYBOARD_TAG),
    ) {
        Column(Modifier.padding(Space.s), verticalArrangement = Arrangement.spacedBy(KeyGap)) {
            model.rows.forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth().height(keyHeight), horizontalArrangement = Arrangement.spacedBy(KeyGap)) {
                    row.forEachIndexed { i, key ->
                        val selected = r == model.row && i == model.selectedIndex
                        PadKeyCap(model, key, selected, Modifier.weight(key.span.toFloat())) {
                            model.select(r, i)
                            model.press(key)?.let(onEdit)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PadKeyCap(model: PadKeyboardModel, key: PadKey, selected: Boolean, modifier: Modifier, onTap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val on = when (key.kind) {
        PadKeyKind.Shift -> model.shift != PadShift.Off
        PadKeyKind.Symbols -> model.page == PadPage.Symbols
        PadKeyKind.Accents -> model.page == PadPage.Accents
        else -> false
    }
    val (container, content) = when {
        key.kind == PadKeyKind.Enter -> colors.primary to colors.onPrimary
        on -> colors.primaryContainer to colors.onPrimaryContainer
        key.kind == PadKeyKind.Char || key.kind == PadKeyKind.Space -> LauncherSurfaces.segment to colors.onSurface
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    val shape = MaterialTheme.shapes.medium
    val ring = LauncherColors.accentText
    val tap by rememberUpdatedState(onTap)
    val description = keyDescription(key)
    Box(
        modifier
            .fillMaxHeight()
            .zIndex(if (selected) 1f else 0f)
            .drawWithContent {
                drawContent()
                if (selected) drawRing(Rect(Offset.Zero, size), shape, ring, 0f)
            }
            .clip(shape)
            .background(container)
            .pointerInput(Unit) { detectTapGestures { tap() } }
            .semantics {
                this.selected = selected
                if (description != null) contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides content) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                KeyFace(model, key)
                buttonHint(key.kind)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.7f), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun KeyFace(model: PadKeyboardModel, key: PadKey) {
    val icon = Modifier.size(Scale.KeyIcon)
    when (key.kind) {
        PadKeyKind.Char -> Text(model.label(key), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 1)
        PadKeyKind.Symbols -> Text(key.text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        PadKeyKind.Accents -> Text("àé", style = MaterialTheme.typography.labelLarge, maxLines = 1)
        PadKeyKind.Shift -> if (model.shift == PadShift.Locked) {
            Icon(Icons.Filled.KeyboardCapslock, null, icon)
        } else {
            Text("⇧", style = MaterialTheme.typography.titleMedium)
        }
        PadKeyKind.Backspace -> Icon(Icons.AutoMirrored.Filled.Backspace, null, icon)
        PadKeyKind.Enter -> Icon(Icons.AutoMirrored.Filled.KeyboardReturn, null, icon)
        PadKeyKind.Space -> Icon(Icons.Filled.SpaceBar, null, icon)
        PadKeyKind.Left -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, icon)
        PadKeyKind.Right -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, icon)
    }
}

/** The controller button that also does what this key does, shown in its corner as on the Xbox keyboard. */
private fun buttonHint(kind: PadKeyKind): String? = when (kind) {
    PadKeyKind.Backspace -> "X"
    PadKeyKind.Space -> "Y"
    PadKeyKind.Left -> "LB"
    PadKeyKind.Right -> "RB"
    PadKeyKind.Symbols -> "LT"
    PadKeyKind.Shift -> "L3"
    else -> null
}

@Composable
private fun keyDescription(key: PadKey): String? = when (key.kind) {
    PadKeyKind.Char -> null
    PadKeyKind.Backspace -> stringResource(R.string.pad_key_backspace)
    PadKeyKind.Enter -> stringResource(R.string.pad_key_enter)
    PadKeyKind.Space -> stringResource(R.string.pad_key_space)
    PadKeyKind.Shift -> stringResource(R.string.pad_key_shift)
    PadKeyKind.Symbols -> stringResource(R.string.pad_key_symbols)
    PadKeyKind.Accents -> stringResource(R.string.pad_key_accents)
    PadKeyKind.Left -> stringResource(R.string.pad_key_left)
    PadKeyKind.Right -> stringResource(R.string.pad_key_right)
}

const val PAD_KEYBOARD_TAG = "padKeyboard"

/**
 * One text field's controller keyboard. While a controller is the last input the field's text input is held back
 * from the system keyboard, so focus landing on the field opens nothing; [show] (A on the field) opens the controller
 * keyboard, which edits the field through the same connection a system keyboard would get.
 */
@Stable
internal class PadFieldState {
    var request: PlatformTextInputMethodRequest? = null

    /** The root view of the field's window: only controller keys sent to that window reach this keyboard. */
    var owner: Any? = null
    var open by mutableStateOf(false)
        private set
    var model by mutableStateOf(PadKeyboardModel())
        private set
    private var connection: InputConnection? = null
    private var editor = EditorInfo()
    private val sink: (KeyEvent) -> Unit = ::key

    fun show(): Boolean {
        if (open) return true
        val r = request ?: return false
        val info = EditorInfo()
        connection = r.createInputConnection(info)
        editor = info
        model = PadKeyboardModel(multiLine = info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
        open = true
        GamepadKeys.startCapture(owner, sink)
        return true
    }

    fun hide() {
        if (!open) return
        open = false
        GamepadKeys.endCapture(sink)
        connection?.closeConnection()
        connection = null
    }

    private fun key(e: KeyEvent) {
        if (e.action != KeyEvent.ACTION_DOWN) return
        model.button(e.keyCode, e.repeatCount)?.let(::apply)
    }

    fun apply(edit: PadEdit) {
        val ic = connection ?: return
        when (edit) {
            is PadEdit.Type -> ic.commitText(edit.text, 1)
            PadEdit.Backspace -> if (ic.getSelectedText(0).isNullOrEmpty()) ic.deleteSurroundingTextInCodePoints(1, 0) else ic.commitText("", 1)
            PadEdit.Left, PadEdit.Right -> moveCursor(ic, edit == PadEdit.Left)
            PadEdit.Enter, PadEdit.Done -> {
                val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
                ic.performEditorAction(if (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) EditorInfo.IME_ACTION_DONE else action)
                hide()
            }
            PadEdit.Close -> hide()
        }
    }

    private fun moveCursor(ic: InputConnection, left: Boolean) {
        val t = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
        val text = t.text ?: return
        val start = minOf(t.selectionStart, t.selectionEnd)
        val end = maxOf(t.selectionStart, t.selectionEnd)
        val to = when {
            start != end -> if (left) start else end
            left -> if (start > 0) Character.offsetByCodePoints(text, start, -1) else 0
            else -> if (end < text.length) Character.offsetByCodePoints(text, end, 1) else text.length
        }
        ic.setSelection(to, to)
    }
}

internal val LocalPadField = staticCompositionLocalOf<PadFieldState?> { null }

/** How much of each window, by its root view, the open controller keyboard covers from the bottom, in pixels. */
internal object PadKeyboardInsets {
    private val heights = mutableStateMapOf<Any, Int>()

    fun height(owner: Any?): Int = owner?.let { heights[it] } ?: 0

    fun set(owner: Any?, px: Int) {
        if (owner != null) heights[owner] = px
    }

    fun clear(owner: Any?) {
        if (owner != null) heights.remove(owner)
    }
}

/** The height the controller keyboard covers at the bottom of this window, for content to leave free below it. */
@Composable
internal fun padKeyboardInset(): Dp {
    val px = PadKeyboardInsets.height(LocalView.current.rootView)
    return with(LocalDensity.current) { px.toDp() }
}

/** The text field that has focus, so a tap anywhere else in the app can let go of it and hide the keyboard. */
internal object FocusedTextField {
    var coordinates: LayoutCoordinates? = null
    var release: (() -> Unit)? = null
}

/**
 * Wraps one text field ([BrickField] does it itself; a search bar's input field is wrapped by its screen): the
 * controller keyboard for it, Back closing that keyboard first, and a tap outside the field letting go of it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PadKeyboardField(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = remember { PadFieldState() }
    val window = LocalView.current.rootView
    state.owner = window
    val focus = LocalFocusManager.current
    val ime = LocalSoftwareKeyboardController.current
    val interceptor = remember(state) {
        PlatformTextInputInterceptor { request, next ->
            snapshotFlow { GamepadKeys.padActive }.collectLatest { pad ->
                if (pad) {
                    state.request = request
                    try {
                        awaitCancellation()
                    } finally {
                        if (state.request === request) state.request = null
                        state.hide()
                    }
                } else {
                    next.startInputMethod(request)
                }
            }
            awaitCancellation()
        }
    }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val release: () -> Unit = remember(focus, ime) { { focus.clearFocus(); ime?.hide() } }
    DisposableEffect(state) {
        onDispose {
            state.hide()
            if (FocusedTextField.release === release) FocusedTextField.release = null
        }
    }
    BackHandler(enabled = state.open) { state.hide() }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(state, windowInfo) {
        var focused = windowInfo.isWindowFocused
        snapshotFlow { windowInfo.isWindowFocused }.collect {
            if (focused && !it) state.hide()
            focused = it
        }
    }
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(state.open, window) {
        if (!state.open) return@LaunchedEffect
        val covered = snapshotFlow { PadKeyboardInsets.height(window) }.first { it > 0 }
        // A frame for the pages to add the keyboard's height below their content before scrolling.
        withFrameNanos {}
        val size = coordinates?.takeIf { it.isAttached }?.size ?: return@LaunchedEffect
        bring.bringIntoView(Rect(0f, 0f, size.width.toFloat(), (size.height + covered).toFloat()))
    }
    Box(
        modifier
            .bringIntoViewRequester(bring)
            .onGloballyPositioned {
                coordinates = it
                if (FocusedTextField.release === release) FocusedTextField.coordinates = it
            }
            .onFocusChanged {
                if (it.hasFocus) {
                    FocusedTextField.coordinates = coordinates
                    FocusedTextField.release = release
                } else if (FocusedTextField.release === release) {
                    FocusedTextField.coordinates = null
                    FocusedTextField.release = null
                }
            },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalPadField provides state) {
            InterceptPlatformTextInput(interceptor) { content() }
        }
    }
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    if (state.open) {
        Popup(
            popupPositionProvider = BottomOfWindow,
            properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false, clippingEnabled = false),
        ) {
            DisposableEffect(window) { onDispose { PadKeyboardInsets.clear(window) } }
            PadKeyboard(
                state.model,
                state::apply,
                Modifier
                    .onSizeChanged { PadKeyboardInsets.set(window, it.height) }
                    .padding(start = Space.s, end = Space.s, top = Space.s, bottom = Space.s + navBar),
            )
        }
    }
}

private object BottomOfWindow : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset((windowSize.width - popupContentSize.width) / 2, windowSize.height - popupContentSize.height)
}

/**
 * For a window's root: any touch marks touch as the last input, and a touch outside the focused text field lets go
 * of it, which hides the keyboard.
 */
internal fun Modifier.releaseFieldOnTouch(host: () -> LayoutCoordinates?): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        GamepadKeys.touched()
        val field = FocusedTextField.coordinates?.takeIf { it.isAttached } ?: return@awaitEachGesture
        val h = host()?.takeIf { it.isAttached } ?: return@awaitEachGesture
        val at = h.localToScreen(down.position)
        val topLeft = field.localToScreen(Offset.Zero)
        val bottomRight = field.localToScreen(Offset(field.size.width.toFloat(), field.size.height.toFloat()))
        if (!Rect(topLeft, bottomRight).contains(at)) FocusedTextField.release?.invoke()
    }
}
