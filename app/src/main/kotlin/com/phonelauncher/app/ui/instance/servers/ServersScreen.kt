package com.phonelauncher.app.ui.instance.servers

import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.gestures.detectDragGestures
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.motion.AppMotion
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.instance.pages.PageFab
import com.phonelauncher.app.ui.instance.pages.PageOverflow
import com.phonelauncher.app.ui.instance.pages.rememberFabVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.instance.pages.JoinButton
import com.phonelauncher.app.ui.instance.pages.LeadingImage
import com.phonelauncher.app.ui.instance.pages.decodeIcon
import com.phonelauncher.content.worlds.ServerEntry
import com.phonelauncher.core.model.ServerAddress

@Composable
fun ServersContent(vm: ServersViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        vm.setVisible(true)
        onPauseOrDispose { vm.setVisible(false) }
    }
    val res = LocalResources.current
    val pendingUndo by vm.pendingUndo.collectAsStateWithLifecycle()
    pendingUndo?.let { deleted ->
        LaunchedEffect(deleted) {
            val text = res.getQuantityString(R.plurals.servers_deleted, deleted.names.size, deleted.names.first(), deleted.names.size)
            if (snackbar.showSnackbar(text, res.getString(R.string.undo), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) vm.undoDelete() else vm.dismissUndo()
        }
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is ServersEvent.Deleted -> Unit
                ServersEvent.SaveFailed -> launch { snackbar.showSnackbar(res.getString(R.string.server_save_failed)) }
                is ServersEvent.Busy -> launch { snackbar.showSnackbar(res.getString(if (e.gameRunning) R.string.pages_game_running else R.string.content_instance_busy)) }
            }
        }
    }
    ServersScreen(
        state = state,
        snackbar = snackbar,
        onBack = onBack,
        actions = ServerActions(vm::refresh, vm::join, vm::add, vm::update, vm::delete, vm::move, vm::onShown),
    )
}

class ServerActions(
    val refresh: () -> Unit,
    val join: (ServerEntry) -> Unit,
    val add: (String, String, Boolean?) -> Unit,
    val update: (Int, String, String, Boolean?) -> Unit,
    val delete: (Set<Int>) -> Unit,
    val move: (Int, Int) -> Unit,
    val shown: (String) -> Unit = {},
)

private fun keyAt(state: ServersUiState, index: Int): String =
    state.serverIds.getOrNull(index)?.toString() ?: "idx-$index"

private enum class ServersPhase { Loading, Empty, List }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ServersScreen(state: ServersUiState, snackbar: SnackbarHostState, onBack: () -> Unit, actions: ServerActions) {
    var editingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable(stateSaver = listSaver(save = { it.toList() }, restore = { it.toSet() })) { mutableStateOf(emptySet<String>()) }
    val selecting = selected.isNotEmpty()
    val launchCard = LocalLaunchCardHeight.current
    val (fabScroll, fabVisible) = rememberFabVisibility()
    val showFab = !state.loading && state.servers.isNotEmpty() && fabVisible && !selecting
    val fabPad = if (showFab) Scale.FabSnackbarOffset else 0.dp
    BackHandler(selecting) { selected = emptySet() }
    LaunchedEffect(state.servers, state.serverIds) {
        val valid = state.servers.indices.mapTo(HashSet()) { keyAt(state, it) }
        selected = selected.filterTo(mutableSetOf()) { it in valid }
    }
    PageScaffold(
        title = if (selecting) stringResource(R.string.pages_selected, selected.size) else stringResource(R.string.page_servers),
        subtitle = state.instanceName.ifEmpty { null }.takeUnless { selecting },
        onBack = if (selecting) ({ selected = emptySet() }) else onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = launchCard + fabPad)) },
        actions = {
            if (selecting) {
                val only = selected.singleOrNull()?.let { k -> state.servers.indices.firstOrNull { keyAt(state, it) == k } }
                if (only != null) {
                    IconAction(Icons.Filled.ArrowUpward, stringResource(R.string.content_move_up), { actions.move(only, only - 1) })
                    IconAction(Icons.Filled.ArrowDownward, stringResource(R.string.content_move_down), { actions.move(only, only + 1) })
                }
                IconAction(Icons.Filled.SelectAll, stringResource(R.string.pages_select_all), { selected = state.servers.indices.map { keyAt(state, it) }.toSet() })
                IconAction(Icons.Filled.Delete, stringResource(R.string.pages_delete), {
                    actions.delete(state.servers.indices.filter { keyAt(state, it) in selected }.toSet())
                    selected = emptySet()
                })
            } else {
                PageOverflow(listOf(MenuEntry(stringResource(R.string.server_refresh), Icons.Filled.Refresh, onClick = actions.refresh)))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val phase = when {
                state.loading -> ServersPhase.Loading
                state.servers.isEmpty() -> ServersPhase.Empty
                else -> ServersPhase.List
            }
            val swap = AppMotion.fadeThrough()
            AnimatedContent(phase, transitionSpec = { swap }, label = "serversPhase", modifier = Modifier.fillMaxSize()) { p ->
                when (p) {
                    ServersPhase.Loading -> LoadingBox()
                    ServersPhase.Empty -> EmptyState(
                        Icons.Filled.Dns,
                        stringResource(R.string.servers_empty_title),
                        stringResource(R.string.servers_empty_body),
                        actionLabel = stringResource(R.string.server_add),
                        onAction = { editingKey = NEW_SERVER_KEY },
                    )
                    ServersPhase.List -> LazyColumn(
                        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = Scale.FabClearance + launchCard),
                        verticalArrangement = Arrangement.spacedBy(SegmentGap),
                        modifier = Modifier.fillMaxSize().nestedScroll(fabScroll),
                    ) {
                        group("servers", header = null, rows = state.servers.mapIndexed { i, s ->
                            val key = keyAt(state, i)
                            GroupRow(key) { seg ->
                                LaunchedEffect(s.address) { actions.shown(s.address) }
                                ServerRow(
                                    entry = s,
                                    index = i,
                                    count = state.servers.size,
                                    ping = state.pings[s.address],
                                    seg = seg,
                                    selecting = selecting,
                                    isSelected = key in selected,
                                    onJoin = if (state.canJoin) ({ actions.join(s) }) else null,
                                    onOpen = { if (selecting) selected = selected.toggle(key) else editingKey = key },
                                    onSelect = { selected = selected.toggle(key) },
                                    onMove = actions.move,
                                )
                            }
                        })
                    }
                }
            }
            if (!state.loading && state.servers.isNotEmpty()) {
                PageFab(
                    text = stringResource(R.string.server_add),
                    icon = Icons.Filled.Add,
                    visible = fabVisible && !selecting,
                    onClick = { editingKey = NEW_SERVER_KEY },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = launchCard).padding(PageMargin),
                )
            }
        }
    }
    editingKey?.let { key ->
        val idx = if (key == NEW_SERVER_KEY) -1 else state.servers.indices.firstOrNull { keyAt(state, it) == key } ?: -1
        val entry = state.servers.getOrNull(idx)
        if (key != NEW_SERVER_KEY && entry == null) {
            editingKey = null
        } else {
            ServerSheet(
                sheetKey = key,
                entry = entry,
                ping = entry?.let { state.pings[it.address] },
                onDismiss = { editingKey = null },
                onSave = { name, address, packs ->
                    if (entry == null) actions.add(name, address, packs) else actions.update(idx, name, address, packs)
                },
                onJoin = if (state.canJoin) ({ entry?.let(actions.join) }) else null,
                onDelete = { if (idx >= 0) actions.delete(setOf(idx)) },
            )
        }
    }
}

private const val NEW_SERVER_KEY = "new"

private fun <T> Set<T>.toggle(item: T) = if (item in this) this - item else this + item

@Composable
private fun favicon(entry: ServerEntry, ping: Ping?): ImageBitmap? {
    val fresh = (ping as? Ping.Ok)?.status?.favicon
    val stored = entry.iconBase64
    val icon by produceState<ImageBitmap?>(null, fresh, stored) {
        value = withContext(Dispatchers.Default) {
            decodeIcon(fresh ?: stored?.takeIf { it.length <= MAX_ICON_BASE64 }?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() })
        }
    }
    return icon
}

/** A 64×64 PNG is at most a few dozen kilobytes; longer text is not worth decoding. */
private const val MAX_ICON_BASE64 = 256 * 1024

@Composable
private fun statusLine(entry: ServerEntry, ping: Ping?): String = when (ping) {
    is Ping.Ok -> {
        val s = ping.status
        listOfNotNull(
            entry.address,
            if (s.online != null && s.max != null) stringResource(R.string.server_players, s.online!!, s.max!!) else null,
            stringResource(R.string.server_latency, s.latencyMs.toInt()),
        ).joinToString(" · ")
    }
    Ping.Failed -> stringResource(R.string.server_unreachable)
    Ping.Pinging, null -> stringResource(R.string.server_pinging)
}

@Composable
private fun ServerRow(
    entry: ServerEntry,
    index: Int,
    count: Int,
    ping: Ping?,
    seg: Seg,
    selecting: Boolean,
    isSelected: Boolean,
    onJoin: (() -> Unit)?,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    onMove: (Int, Int) -> Unit,
) {
    val icon = favicon(entry, ping)
    val name = entry.name.ifBlank { entry.address }
    var drag by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(0) }
    val current by rememberUpdatedState(index)
    val total by rememberUpdatedState(count)
    val moveUp = stringResource(R.string.content_move_up)
    val moveDown = stringResource(R.string.content_move_down)
    SegmentedRow(
        seg = seg,
        modifier = Modifier
            .semantics {
                customActions = listOfNotNull(
                    if (index > 0) CustomAccessibilityAction(moveUp) { onMove(index, index - 1); true } else null,
                    if (index < count - 1) CustomAccessibilityAction(moveDown) { onMove(index, index + 1); true } else null,
                )
            }
            .onSizeChanged { height = it.height }
            .zIndex(if (drag != 0f) 1f else 0f)
            .graphicsLayer { translationY = drag },
        headline = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supporting = {
            Column {
                (ping as? Ping.Ok)?.status?.motd?.takeIf { it.isNotBlank() }?.let { motd ->
                    Text(motdText(motd), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    statusLine(entry, ping),
                    color = if (ping == Ping.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        leading = {
            if (selecting) {
                IconBadge(
                    if (isSelected) Icons.Filled.Check else Icons.Filled.Dns,
                    container = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    content = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                )
            } else {
                LeadingImage(icon, Icons.Filled.Dns)
            }
        },
        trailing = {
            if (selecting) {
                val haptics = LocalHapticFeedback.current
                val reorderLabel = stringResource(R.string.server_reorder, name)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(Scale.TouchTarget)
                        .semantics { contentDescription = reorderLabel }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) },
                                onDragEnd = { drag = 0f },
                                onDragCancel = { drag = 0f },
                            ) { change, amount ->
                                change.consume()
                                drag += amount.y
                                val step = height + SegmentGap.toPx()
                                val by = when {
                                    drag > step / 2 && current < total - 1 -> 1
                                    drag < -step / 2 && current > 0 -> -1
                                    else -> 0
                                }
                                if (by != 0) {
                                    onMove(current, current + by)
                                    drag -= by * step
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                }
                            }
                        },
                ) {
                    Icon(
                        Icons.Filled.DragHandle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (onJoin != null) {
                JoinButton(stringResource(R.string.join_named, name), onJoin)
            }
        },
        onClick = onOpen,
        onLongClick = onSelect.takeUnless { selecting },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ServerSheet(
    sheetKey: String,
    entry: ServerEntry?,
    ping: Ping?,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean?) -> Unit,
    onJoin: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val defaultName = stringResource(R.string.server_default_name)
    var name by rememberSaveable(sheetKey) { mutableStateOf(entry?.name ?: defaultName) }
    var address by rememberSaveable(sheetKey) { mutableStateOf(entry?.address.orEmpty()) }
    var packs by rememberSaveable(sheetKey) { mutableStateOf(entry?.acceptTextures) }
    val addressOk = ServerAddress.parse(address) != null
    BrickSheet(
        onDismiss,
        title = if (entry == null) stringResource(R.string.server_add) else null,
    ) {
        val hideAndRun = rememberHideAndRun()
        if (entry != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LeadingImage(favicon(entry, ping), Icons.Filled.Dns, size = Scale.SheetIcon)
                Spacer(Modifier.width(Space.l))
                Column(Modifier.weight(1f)) {
                    Text(entry.name.ifBlank { entry.address }, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    (ping as? Ping.Ok)?.status?.let { s ->
                        if (s.motd.isNotBlank()) Text(motdText(s.motd), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(s.versionName, s.sample.takeIf { it.isNotEmpty() }?.joinToString(", ")).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        statusLine(entry, ping),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ping == Ping.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        BrickField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.server_name),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        BrickField(
            value = address,
            onValueChange = { address = it.trim() },
            label = stringResource(R.string.server_address),
            singleLine = true,
            isError = address.isNotEmpty() && !addressOk,
            supportingText = if (address.isNotEmpty() && !addressOk) stringResource(R.string.server_address_bad) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
            GroupHeader(stringResource(R.string.server_resource_packs), first = true)
            ConnectedChoice(
                options = listOf(
                    Choice<Boolean?>(null, stringResource(R.string.server_packs_prompt)),
                    Choice<Boolean?>(true, stringResource(R.string.server_packs_enabled)),
                    Choice<Boolean?>(false, stringResource(R.string.server_packs_disabled)),
                ),
                selected = packs,
                onSelect = { packs = it },
            )
        }
        MainButton(
            stringResource(R.string.pages_save),
            { hideAndRun { onSave(name.ifBlank { defaultName }, address, packs) } },
            Modifier.fillMaxWidth(),
            enabled = addressOk,
        )
        if (entry != null) {
            val rows = listOfNotNull(
                onJoin?.let { Triple(R.string.pages_join, Icons.Filled.PlayArrow, it) },
                Triple(R.string.pages_delete, Icons.Filled.Delete, onDelete),
            )
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                rows.forEachIndexed { i, (label, glyph, action) ->
                    val destructive = label == R.string.pages_delete
                    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    SegmentedRow(
                        seg = Seg(i, rows.size),
                        headline = { Text(stringResource(label), color = color) },
                        leading = { Icon(glyph, null, tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = { hideAndRun(action) },
                    )
                }
            }
        }
    }
}

private val MOTD_COLORS = listOf(
    0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
    0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
).map { Color(0xFF000000 or it.toLong()) }

/** Renders `§` codes with the game's 16 colors, darkened on light themes so yellow and white stay readable. */
@Composable
fun motdText(motd: String): AnnotatedString {
    val dark = MaterialTheme.colorScheme.surface.luminanceBelowHalf()
    val base = MaterialTheme.colorScheme.onSurfaceVariant
    return remember(motd, dark, base) {
        buildAnnotatedString {
            var color: Color? = null
            var bold = false
            var italic = false
            var underline = false
            var strike = false
            var i = 0
            val plain = StringBuilder()
            fun flush() {
                if (plain.isEmpty()) return
                val c = color?.let { if (dark) it else lerp(it, Color.Black, 0.45f) } ?: base
                withStyle(
                    SpanStyle(
                        color = c,
                        fontWeight = if (bold) FontWeight.Bold else null,
                        fontStyle = if (italic) FontStyle.Italic else null,
                        textDecoration = TextDecoration.combine(listOfNotNull(TextDecoration.Underline.takeIf { underline }, TextDecoration.LineThrough.takeIf { strike })),
                    ),
                ) { append(plain.toString()) }
                plain.clear()
            }
            while (i < motd.length) {
                val ch = motd[i]
                if (ch == '§' && i + 1 < motd.length) {
                    flush()
                    when (val code = motd[i + 1].lowercaseChar()) {
                        in '0'..'9', in 'a'..'f' -> {
                            color = MOTD_COLORS["0123456789abcdef".indexOf(code)]
                            bold = false; italic = false; underline = false; strike = false
                        }
                        'l' -> bold = true
                        'o' -> italic = true
                        'n' -> underline = true
                        'm' -> strike = true
                        'r' -> { color = null; bold = false; italic = false; underline = false; strike = false }
                    }
                    i += 2
                    continue
                }
                plain.append(ch)
                i++
            }
            flush()
        }
    }
}

private fun Color.luminanceBelowHalf(): Boolean = (0.2126f * red + 0.7152f * green + 0.0722f * blue) < 0.5f
