package com.phonelauncher.app.ui.controller

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.InfoButton
import com.phonelauncher.app.ui.components.LauncherSlider
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.WhySheet
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.components.itemKeys
import com.phonelauncher.engine.controls.ControlKeys
import com.phonelauncher.engine.controls.GameControls
import com.phonelauncher.engine.controls.Gamepad
import com.phonelauncher.engine.controls.PadSettings
import com.phonelauncher.engine.controls.PadSettingsStore
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Layer { WORLD, MENU }

/**
 * Controller settings, global or for one instance ([instanceScoped]). The launcher shows it as a page and the game as
 * a panel over the world; both save at once, and the running game picks changes up live.
 */
@Composable
fun ControllerScreen(store: PadSettingsStore, instanceScoped: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state = remember(store) { ControllerState(store, scope) }
    LifecycleResumeEffect(state) {
        val job = scope.launch { state.load() }
        onPauseOrDispose { job.cancel() }
    }
    val context = LocalContext.current
    val pads by remember(context) { PadDevices.flow(context) }.collectAsState(remember { PadDevices.connected() })
    val live = rememberPadLive()
    var pickLayer by rememberSaveable { mutableStateOf<Layer?>(null) }
    var pickButton by rememberSaveable { mutableStateOf(0) }
    var lastPickedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val capture = remember { RemapCapture(Gamepad.remappable.toSet()) }
    var captureLayer by rememberSaveable { mutableStateOf(Layer.WORLD) }
    var secondsLeft by remember { mutableIntStateOf(0) }
    val mainListState = rememberLazyListState()
    val returnFocus = remember { FocusRequester() }
    DisposableEffect(live, capture) {
        live.intercept = { e ->
            val pad = e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)
            when (val r = capture.key(e.keyCode, e.action == KeyEvent.ACTION_DOWN, e.repeatCount, pad, e.eventTime)) {
                RemapCapture.Result.Pass -> false
                RemapCapture.Result.Swallow -> true
                is RemapCapture.Result.Picked -> {
                    pickButton = r.button
                    pickLayer = captureLayer
                    true
                }
            }
        }
        onDispose { live.intercept = null }
    }
    LaunchedEffect(capture.waiting) {
        while (capture.waiting) {
            val now = SystemClock.uptimeMillis()
            secondsLeft = ((capture.remainingMs(now) + 999) / 1000).toInt()
            if (capture.expire(now)) break
            delay(250)
        }
    }
    val picking = pickLayer
    LaunchedEffect(picking, info, confirmReset) {
        if (picking != null || info || confirmReset) capture.cancel()
    }
    LaunchedEffect(picking, pickButton) {
        if (picking != null) lastPickedKey = "$picking-$pickButton"
    }
    BackHandler(capture.waiting) { capture.cancel() }
    BackHandler(picking != null) { pickLayer = null }
    PageScaffold(
        title = if (picking != null) Gamepad.buttonName(pickButton) else stringResource(R.string.controller_title),
        onBack = if (picking != null) ({ pickLayer = null }) else onBack,
        actions = { if (picking == null && !capture.waiting) InfoButton({ info = true }) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            if (!state.loaded) {
                LoadingBox()
                return@Box
            }
            val pad = state.shown
            if (picking != null) {
                val current = if (picking == Layer.WORLD) pad.world(pickButton) else pad.menu(pickButton)
                val default = if (picking == Layer.WORLD) Gamepad.worldButton(pickButton) else Gamepad.menuButton(pickButton)
                val choices = remember(picking, pickButton) {
                    listOf(default) + (listOf(ControlKeys.NONE) + ControlKeys.choices.map { it.code })
                        .filter { it != default && it !in ControlKeys.specials }
                }
                val pickListState = remember(picking, pickButton) { LazyListState() }
                val selectedIndex = choices.indexOf(current).coerceAtLeast(0)
                val selectedFocus = remember(picking, pickButton) { FocusRequester() }
                LaunchedEffect(picking, pickButton) {
                    pickListState.scrollToItem(selectedIndex)
                    withFrameNanos { }
                    runCatching { selectedFocus.requestFocus() }
                }
                LazyColumn(
                    state = pickListState,
                    contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl + LocalLaunchCardHeight.current),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                    modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
                ) {
                    group("pick", null, first = true, rows = choices.mapIndexed { i, code ->
                        GroupRow("$i-$code") { seg ->
                            SegmentedPickRow(
                                seg,
                                selected = code == current,
                                onClick = {
                                    val button = pickButton
                                    state.edit { if (picking == Layer.WORLD) it.withWorld(button, code) else it.withMenu(button, code) }
                                    pickLayer = null
                                },
                                headline = { Text(keyTitle(code)) },
                                supporting = if (i == 0) ({ Text(stringResource(R.string.controller_default)) }) else null,
                                modifier = if (i == selectedIndex) Modifier.focusRequester(selectedFocus) else Modifier,
                            )
                        }
                    })
                }
            } else {
                val mainItems: LazyListScope.() -> Unit = {
                    if (instanceScoped) {
                        group("own", null, first = true, rows = listOf(
                            GroupRow("own") { seg ->
                                SegmentedSwitchRow(
                                    seg, stringResource(R.string.controller_own), state.ownOn, state::setOwn,
                                    leading = { IconBadge(Icons.Filled.Person) },
                                )
                            },
                        ))
                    }
                    group("pads", { stringResource(R.string.controller_connected) }, first = !instanceScoped, rows = buildList {
                        if (pads.isEmpty()) {
                            add(GroupRow("none") { seg -> SegmentedRow(seg, stringResource(R.string.controller_none), leading = { IconBadge(Icons.Filled.Gamepad) }) })
                        }
                        pads.forEach { p -> add(GroupRow("pad-${p.id}") { seg -> SegmentedRow(seg, p.name, leading = { IconBadge(Icons.Filled.Gamepad) }) }) }
                        add(GroupRow("test") { seg -> TestBox(seg, live) })
                    })
                    group("sticks", { stringResource(R.string.controller_sticks) }, rows = listOf(
                        GroupRow("look") { seg ->
                            PadSlider(seg, Icons.Filled.Speed, stringResource(R.string.controller_look_speed), pad.lookSpeed, PadSettings.MIN_SPEED, PadSettings.MAX_SPEED) { v ->
                                state.edit { it.copy(lookSpeed = v) }
                            }
                        },
                        GroupRow("invert") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.controller_invert_y), pad.invertY, { on -> state.edit { it.copy(invertY = on) } },
                                leading = { IconBadge(Icons.Filled.SwapVert) },
                            )
                        },
                        GroupRow("left") { seg ->
                            PadSlider(seg, Icons.Filled.TouchApp, stringResource(R.string.controller_left_deadzone), pad.leftDeadzone, PadSettings.MIN_DEADZONE, PadSettings.MAX_DEADZONE) { v ->
                                state.edit { it.copy(leftDeadzone = v) }
                            }
                        },
                        GroupRow("right") { seg ->
                            PadSlider(seg, Icons.Filled.TouchApp, stringResource(R.string.controller_right_deadzone), pad.rightDeadzone, PadSettings.MIN_DEADZONE, PadSettings.MAX_DEADZONE) { v ->
                                state.edit { it.copy(rightDeadzone = v) }
                            }
                        },
                        GroupRow("swap") { seg ->
                            SegmentedSwitchRow(
                                seg, stringResource(R.string.controller_swap), pad.swapSticks, { on -> state.edit { it.copy(swapSticks = on) } },
                                leading = { IconBadge(Icons.Filled.SwapHoriz) },
                            )
                        },
                    ))
                    for (layer in Layer.entries) {
                        val title = if (layer == Layer.WORLD) R.string.controller_world else R.string.controller_menu
                        val waiting = capture.waiting && captureLayer == layer
                        val captureRow = GroupRow("$layer-capture") { seg ->
                            SegmentedRow(
                                seg,
                                stringResource(if (waiting) R.string.controller_capture_waiting else R.string.controller_capture),
                                body = if (waiting) stringResource(R.string.controller_capture_cancel, secondsLeft) else null,
                                leading = { IconBadge(Icons.Filled.Gamepad) },
                                onClick = {
                                    if (waiting) {
                                        capture.cancel()
                                    } else {
                                        captureLayer = layer
                                        capture.start(SystemClock.uptimeMillis())
                                    }
                                },
                            )
                        }
                        val extraButtons = (if (layer == Layer.WORLD) pad.worldMap.keys else pad.menuMap.keys)
                            .filter { it !in Gamepad.remappable }.sorted()
                        group("map-$layer", { stringResource(title) }, rows = listOf(captureRow) + (Gamepad.remappable + extraButtons).map { button ->
                            val rowKey = "$layer-$button"
                            GroupRow(rowKey) { seg ->
                                val code = if (layer == Layer.WORLD) pad.world(button) else pad.menu(button)
                                SegmentedRow(
                                    seg, Gamepad.buttonName(button),
                                    body = keyTitle(code),
                                    onClick = { pickButton = button; pickLayer = layer },
                                    modifier = if (lastPickedKey == rowKey) Modifier.focusRequester(returnFocus) else Modifier,
                                )
                            }
                        })
                    }
                    group("reset", null, rows = listOf(
                        GroupRow("reset") { seg ->
                            SegmentedRow(
                                seg, stringResource(R.string.controller_reset),
                                leading = { IconBadge(Icons.Filled.RestartAlt) },
                                onClick = { confirmReset = true },
                            )
                        },
                    ))
                }
                LaunchedEffect(Unit) {
                    val rowKey = lastPickedKey ?: return@LaunchedEffect
                    withFrameNanos { }
                    // A row scrolled out of view is not composed, so it can't take focus until it is scrolled back.
                    val index = itemKeys(mainItems).indexOf("map-${rowKey.substringBefore('-')}-$rowKey")
                    if (index >= 0 && mainListState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                        mainListState.scrollToItem(index)
                        withFrameNanos { }
                    }
                    runCatching { returnFocus.requestFocus() }
                    lastPickedKey = null
                }
                LazyColumn(
                    state = mainListState,
                    contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl + LocalLaunchCardHeight.current),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                    modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
                    content = mainItems,
                )
            }
        }
    }
    if (confirmReset) {
        BrickDialog(
            onDismissRequest = { confirmReset = false },
            title = stringResource(R.string.controller_reset),
            confirmButton = {
                DialogButton(
                    stringResource(R.string.controller_reset),
                    {
                        confirmReset = false
                        state.edit { PadSettings() }
                    },
                    destructive = true,
                )
            },
            dismissButton = { DialogButton(stringResource(R.string.cancel), { confirmReset = false }) },
        )
    }
    if (info) {
        WhySheet(
            stringResource(R.string.controller_title),
            listOf(
                stringResource(R.string.controller_info_open),
                stringResource(R.string.controller_info_layers),
                stringResource(R.string.controller_info_own),
            ),
            onDismiss = { info = false },
        )
    }
}

@Composable
private fun keyTitle(code: Int): String {
    if (code == ControlKeys.NONE) return stringResource(R.string.controller_unbound)
    val action = ControlKeys.choice(code)?.action
    return if (action != null) stringResource(GameControls.actionName(action)) else ControlKeys.name(code)
}

@Composable
private fun PadSlider(seg: Seg, icon: ImageVector, name: String, value: Float, min: Float, max: Float, onDone: (Float) -> Unit) {
    fun snap(v: Float) = ((v * 20).roundToInt() / 20f).coerceIn(min, max)
    var local by remember(value) { mutableFloatStateOf(value) }
    val text = stringResource(R.string.percent, (snap(local) * 100).roundToInt())
    SegmentedBox(seg, contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.l, bottom = Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            IconBadge(icon)
            Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).clearAndSetSemantics {})
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics {})
        }
        LauncherSlider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = {
                local = snap(local)
                onDone(local)
            },
            valueRange = min..max,
            name = name,
            valueText = text,
            keyStep = 0.05f,
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}

/** The live test: buttons held now, both sticks and both triggers. */
@Composable
private fun TestBox(seg: Seg, live: PadLive) {
    SegmentedBox(seg) {
        Text(stringResource(R.string.controller_test), style = MaterialTheme.typography.titleMedium)
        Text(
            live.pressed.joinToString("  ") { Gamepad.buttonName(it) }.ifEmpty { stringResource(R.string.controller_test_hint) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        val ring = MaterialTheme.colorScheme.outlineVariant
        val dot = MaterialTheme.colorScheme.primary
        val track = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.size(width = 240.dp, height = 72.dp).clearAndSetSemantics {}) {
            val r = size.height / 2
            fun stick(cx: Float, x: Float, y: Float) {
                drawCircle(ring, r - 2f, Offset(cx, r), style = Stroke(2.dp.toPx()))
                drawCircle(dot, 6.dp.toPx(), Offset(cx + x * (r - 8.dp.toPx()), r + y * (r - 8.dp.toPx())))
            }
            fun trigger(left: Float, v: Float) {
                val w = 12.dp.toPx()
                val corner = CornerRadius(w / 2)
                drawRoundRect(track, Offset(left, 0f), Size(w, size.height), corner)
                val h = size.height * v.coerceIn(0f, 1f)
                if (h > 0f) drawRoundRect(dot, Offset(left, size.height - h), Size(w, h), corner)
            }
            trigger(0f, live.leftTrigger)
            stick(24.dp.toPx() + r, live.leftX, live.leftY)
            stick(size.width - 24.dp.toPx() - r, live.rightX, live.rightY)
            trigger(size.width - 12.dp.toPx(), live.rightTrigger)
        }
    }
}
