package com.phonelauncher.app.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BackButton
import com.phonelauncher.app.ui.components.BarControls
import com.phonelauncher.app.ui.components.BarTitle
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconToggle
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainFab
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.focusRing
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search, wrap, follow and scroll state of one log view; kept across tab switches and rotation. */
class LogViewState(searching: Boolean, query: String, wrap: Boolean, follow: Boolean = true, index: Int = 0, offset: Int = 0) {
    var searching by mutableStateOf(searching)
    var query by mutableStateOf(query)
    var wrap by mutableStateOf(wrap)
    var current by mutableIntStateOf(0)
    var follow by mutableStateOf(follow)
    val list = LazyListState(index, offset)
}

internal val LogViewStateSaver = listSaver<LogViewState, Any>(
    save = { listOf(it.searching, it.query, it.wrap, it.follow, it.list.firstVisibleItemIndex, it.list.firstVisibleItemScrollOffset) },
    restore = { LogViewState(it[0] as Boolean, it[1] as String, it[2] as Boolean, it[3] as Boolean, it[4] as Int, it[5] as Int) },
)

@Composable
fun rememberLogViewState(): LogViewState = rememberSaveable(saver = LogViewStateSaver) { LogViewState(searching = false, query = "", wrap = true) }

/** The page scaffold: small top bar with back, the page title and the instance name under it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LogPage(
    title: String,
    instanceName: String?,
    onBack: () -> Unit,
    snackbar: SnackbarHostState,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = LauncherSurfaces.page,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
        topBar = {
            TopAppBar(
                title = { BarTitle(title, maxLines = 1) },
                subtitle = { instanceName?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = { BackButton(onBack) },
                actions = { BarControls { actions() } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LauncherSurfaces.page, scrolledContainerColor = LauncherSurfaces.page),
            )
        },
        content = content,
    )
}

/** Search and Wrap lines in the bar; Copy all, Share log, Upload log and any [extra] entries in the overflow menu. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LogActions(
    view: LogViewState,
    busy: Boolean,
    enabled: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onUpload: () -> Unit,
    extra: List<MenuEntry> = emptyList(),
) {
    IconAction(
        if (view.searching) Icons.Filled.Close else Icons.Filled.Search,
        stringResource(if (view.searching) R.string.logs_search_close else R.string.logs_search),
        { view.searching = !view.searching; if (!view.searching) view.query = "" },
        enabled = enabled,
    )
    IconToggle(Icons.AutoMirrored.Filled.WrapText, stringResource(R.string.logs_wrap), view.wrap, { view.wrap = it }, enabled = enabled)
    if (busy) {
        Box(Modifier.padding(Space.m)) { LoadingIndicator(Modifier.size(Scale.InlineLoading)) }
        return
    }
    var menu by remember { mutableStateOf(false) }
    val entries = (if (enabled) listOf(
        MenuEntry(stringResource(R.string.logs_copy_all), Icons.Filled.ContentCopy) { menu = false; onCopy() },
        MenuEntry(stringResource(R.string.logs_share), Icons.Filled.Share) { menu = false; onShare() },
        MenuEntry(stringResource(R.string.logs_upload), Icons.Filled.CloudUpload) { menu = false; onUpload() },
    ) else emptyList()) + extra.map { e -> MenuEntry(e.text, e.icon, e.selected) { menu = false; e.onClick() } }
    Box {
        IconAction(Icons.Filled.MoreVert, stringResource(R.string.logs_more), { menu = true }, enabled = entries.isNotEmpty())
        ExpressiveMenu(
            expanded = menu && entries.isNotEmpty(),
            onDismissRequest = { menu = false },
            entries = entries,
        )
    }
}

/** Snackbars and system sheets for what a log view model reports. */
@Composable
fun LogEventEffect(events: Flow<LogEvent>, snackbar: SnackbarHostState, onDeleted: suspend (String) -> Unit = {}) {
    val context = LocalContext.current
    val res = LocalResources.current
    val currentOnDeleted by rememberUpdatedState(onDeleted)
    LaunchedEffect(events) {
        events.collect { e ->
            when (e) {
                is LogEvent.ShareReady -> if (!Share.file(context, e.file, "text/plain")) snackbar.showSnackbar(res.getString(R.string.logs_failed))
                is LogEvent.CopyReady -> {
                    val ok = copyToClipboard(context, e.text)
                    // Android 13 and newer confirm a copy themselves.
                    if (!ok) snackbar.showSnackbar(res.getString(R.string.logs_too_long_to_copy))
                    else if (Build.VERSION.SDK_INT < 33) snackbar.showSnackbar(res.getString(R.string.logs_copied))
                }
                LogEvent.TooLongToCopy -> snackbar.showSnackbar(res.getString(R.string.logs_too_long_to_copy))
                LogEvent.Failed -> snackbar.showSnackbar(res.getString(R.string.logs_failed))
                is LogEvent.Deleted -> currentOnDeleted(e.name)
                is LogEvent.DeletedAll -> snackbar.showSnackbar(res.getQuantityString(R.plurals.logs_deleted_all, e.count, e.count))
            }
        }
    }
}

internal fun copyToClipboard(context: Context, text: String, sensitive: Boolean = true): Boolean = try {
    val clip = ClipData.newPlainText("log", text)
    // ClipDescription.EXTRA_IS_SENSITIVE, a constant only from API 33; older versions ignore it.
    if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    true
} catch (_: Exception) {
    false
}

/**
 * The log itself: a search row, the lines in monospace with levels colored, and, for a [live] log, a button
 * back to the newest line once the user scrolls away from it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LogBody(lines: List<LogLine>, view: LogViewState, live: Boolean, onCopyLine: (LogLine) -> Unit, modifier: Modifier = Modifier) {
    val list = view.list
    val scope = rememberCoroutineScope()
    val searched by produceState(Found("", emptyList(), emptyList()), lines, view.query) {
        val q = view.query
        val previous = value.takeIf { it.query == q }?.let { LogSearch.Previous(it.lines, it.matches) }
        value = Found(q, lines, withContext(Dispatchers.Default) { LogSearch.find(lines, q, previous) })
    }
    val found = remember(searched, lines) { searched.carriedTo(lines) }
    val matches = found.matches
    val clampedIndex = view.current.coerceIn(0, (matches.size - 1).coerceAtLeast(0))
    val current = matches.getOrNull(clampedIndex)

    fun show(index: Int) {
        if (matches.isEmpty()) return
        view.current = Math.floorMod(index, matches.size)
        view.follow = false
        scope.launch { list.scrollToItem((matches[view.current].line - 3).coerceAtLeast(0)) }
    }

    LaunchedEffect(list) {
        var userScrolled = false
        launch {
            list.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) userScrolled = true
            }
        }
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (scrolling, forward) ->
            if (scrolling && list.lastScrolledBackward) view.follow = false
            if (!scrolling && userScrolled) {
                userScrolled = false
                if (!forward) view.follow = true
            }
        }
    }
    LaunchedEffect(lines, view.follow) {
        if (live && view.follow && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex)
    }
    LaunchedEffect(found.query) { if (matches.isNotEmpty()) show(0) else view.current = 0 }

    Column(modifier) {
        AnimatedVisibility(view.searching, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
            SearchRow(view, matches.size, onPrevious = { show(clampedIndex - 1) }, onNext = { show(clampedIndex + 1) })
        }
        Box(Modifier.weight(1f)) {
            Surface(
                color = LauncherSurfaces.segment,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = PageMargin, end = PageMargin, bottom = Space.s + LocalLaunchCardHeight.current)
                    .logKeys(list, scope, onBack = { view.follow = false }, onEnd = { if (live) view.follow = true })
                    .focusRing(MaterialTheme.shapes.large)
                    .focusable(),
            ) {
                Box {
                    LogLines(lines, view.wrap, found, current, list, onCopyLine)
                    LogScrollbar(list, onDragStart = { view.follow = false }, modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = live && !view.follow && lines.isNotEmpty(),
                enter = AppMotion.popIn(),
                exit = AppMotion.popOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = Space.xl, bottom = Space.xl + LocalLaunchCardHeight.current),
            ) {
                MainFab(stringResource(R.string.logs_jump_to_end), Icons.Filled.ArrowDownward, { view.follow = true })
            }
        }
    }
}

internal class Found(val query: String, val lines: List<LogLine>, val matches: List<LogMatch>) {
    /**
     * These matches moved onto [next] while its own search runs, so highlights stay up as a live log grows; none
     * when [next] doesn't continue [lines].
     */
    fun carriedTo(next: List<LogLine>): Found {
        if (next === lines) return this
        val dropped = linesDroppedSince(lines, next) ?: return Found(query, next, emptyList())
        val moved = if (dropped == 0) matches else matches.mapNotNull { m -> if (m.line < dropped) null else m.copy(line = m.line - dropped) }
        return Found(query, next, moved)
    }
}

@Composable
private fun SearchRow(view: LogViewState, count: Int, onPrevious: () -> Unit, onNext: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().padding(start = Space.l, end = Space.s, bottom = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        BrickField(
            value = view.query,
            onValueChange = { view.query = it },
            placeholder = stringResource(R.string.logs_search_hint),
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (view.query.isEmpty()) null else {
                {
                    Text(
                        if (count == 0) stringResource(R.string.logs_no_matches)
                        else stringResource(R.string.logs_match_count, view.current.coerceIn(0, count - 1) + 1, count),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(end = Space.l).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onNext() }),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        IconAction(Icons.Filled.KeyboardArrowUp, stringResource(R.string.logs_previous_match), onPrevious, enabled = count > 0)
        IconAction(Icons.Filled.KeyboardArrowDown, stringResource(R.string.logs_next_match), onNext, enabled = count > 0)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LogLines(lines: List<LogLine>, wrap: Boolean, found: Found, current: LogMatch?, list: LazyListState, onCopyLine: (LogLine) -> Unit) {
    val activeMatches = if (found.lines === lines) found.matches else emptyList()
    val byLine = remember(activeMatches) { activeMatches.groupBy { it.line } }
    val colors = levelColors()
    val hit = SpanStyle(background = MaterialTheme.colorScheme.secondaryContainer, color = MaterialTheme.colorScheme.onSecondaryContainer)
    val currentHit = SpanStyle(background = MaterialTheme.colorScheme.primary, color = MaterialTheme.colorScheme.onPrimary)
    val dim = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = Space.s).fadeEdges(EdgeFade)) {
        val width = maxWidth
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(horizontal = Space.m, vertical = Space.s),
            modifier = if (wrap) Modifier.fillMaxSize() else Modifier.fillMaxHeight().horizontalScroll(rememberScrollState()).widthIn(min = width),
        ) {
            itemsIndexed(lines, contentType = { _, _ -> 0 }) { i, line ->
                val lineMatches = byLine[i]
                val tags = remember(line) { LogLevels.tags(line.text) }
                val text = formatLogLine(line, tags, lineMatches, current, colors.getValue(line.level), dim, hit, currentHit)
                Text(
                    text,
                    style = style,
                    color = colors.getValue(line.level),
                    softWrap = wrap,
                    modifier = (if (wrap) Modifier.fillMaxWidth() else Modifier)
                        .focusProperties { canFocus = false }
                        .combinedClickable(
                            onClick = {},
                            onLongClickLabel = stringResource(R.string.logs_copy_line),
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onCopyLine(line)
                            },
                        ),
                )
            }
        }
    }
}

internal fun formatLogLine(
    line: LogLine,
    tags: LogTags?,
    matches: List<LogMatch>?,
    current: LogMatch?,
    levelColor: Color,
    dimStyle: SpanStyle,
    hitStyle: SpanStyle,
    currentHitStyle: SpanStyle,
): AnnotatedString = if (matches == null && tags == null) {
    AnnotatedString(line.text)
} else {
    buildAnnotatedString {
        append(line.text)
        if (tags != null) {
            addStyle(dimStyle, 0, tags.prefixEnd.coerceAtMost(line.text.length))
            addStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.Bold), tags.level.first, (tags.level.last + 1).coerceAtMost(line.text.length))
        }
        matches?.forEach { m ->
            val start = m.start.coerceIn(0, line.text.length)
            val end = m.end.coerceIn(0, line.text.length)
            if (start < end) addStyle(if (m == current) currentHitStyle else hitStyle, start, end)
        }
    }
}

private val EdgeFade = Space.s

/** How much of the visible log one D-pad press scrolls, leaving a few lines from the last page in view. */
private const val PageFraction = 0.85f

/**
 * The log is one focus stop for a controller or keyboard: the D-pad and stick page it up and down, and leave it at its
 * top or end so focus can still reach the bar and the buttons. L2 and R2, Home and End jump to the start and end.
 */
private fun Modifier.logKeys(list: LazyListState, scope: CoroutineScope, onBack: () -> Unit, onEnd: () -> Unit): Modifier {
    var job: Job? = null
    fun run(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch { block() }
    }
    return onPreviewKeyEvent { e ->
        val code = e.nativeKeyEvent.keyCode
        val page = list.layoutInfo.viewportSize.height * PageFraction
        val repeat = e.nativeKeyEvent.repeatCount > 0
        val up = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_PAGE_UP
        val down = code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN
        val start = code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_MOVE_HOME
        val end = code == KeyEvent.KEYCODE_BUTTON_R2 || code == KeyEvent.KEYCODE_MOVE_END
        when {
            !(up && list.canScrollBackward) && !(down && list.canScrollForward) && !start && !end -> false
            e.type != KeyEventType.KeyDown -> true
            up -> {
                onBack()
                run { if (repeat) list.scrollBy(-page) else list.animateScrollBy(-page) }
                true
            }
            down -> {
                run {
                    if (repeat) list.scrollBy(page) else list.animateScrollBy(page)
                    if (!list.canScrollForward) onEnd()
                }
                true
            }
            start -> {
                onBack()
                run { list.scrollToItem(0) }
                true
            }
            else -> {
                run {
                    val last = list.layoutInfo.totalItemsCount - 1
                    if (last >= 0) list.scrollToItem(last)
                    onEnd()
                }
                true
            }
        }
    }
}

/** Fades the content out over its first and last [fade], so a line cut by the edge of the card never shows as half a line. */
private fun Modifier.fadeEdges(fade: Dp): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val f = fade.toPx()
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = f), size = Size(size.width, f), blendMode = BlendMode.DstIn)
    drawRect(
        Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = size.height - f, endY = size.height),
        topLeft = Offset(0f, size.height - f), size = Size(size.width, f), blendMode = BlendMode.DstIn,
    )
}

/** A thumb at the end of the log that shows while it scrolls and can be dragged to run through the whole log. */
@Composable
private fun LogScrollbar(list: LazyListState, onDragStart: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    LaunchedEffect(list.isScrollInProgress) {
        if (list.isScrollInProgress) recent = true else {
            delay(900)
            recent = false
        }
    }
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val shown by remember(list) { derivedStateOf { (recent || dragging) && list.layoutInfo.totalItemsCount > 1 } }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "logThumb")
    var dragJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    BoxWithConstraints(
        modifier.width(28.dp).then(
            if (!shown) Modifier else Modifier.pointerInput(list) {
                detectVerticalDragGestures(
                    onDragStart = {
                        dragging = true
                        currentOnDragStart()
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    val info = list.layoutInfo
                    val count = info.totalItemsCount
                    if (count <= 1) return@detectVerticalDragGestures
                    val visible = info.visibleItemsInfo.size
                    val maxIndex = (count - visible).coerceAtLeast(1)
                    val f = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val target = (f * maxIndex).toInt().coerceIn(0, count - 1)
                    dragJob?.cancel()
                    dragJob = scope.launch { list.scrollToItem(target) }
                }
            },
        ),
    ) {
        val thumb = 56.dp
        val travelPx = with(LocalDensity.current) { (maxHeight - thumb).coerceAtLeast(0.dp).toPx() }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .graphicsLayer {
                    val info = list.layoutInfo
                    val total = info.totalItemsCount
                    val maxIndex = (total - info.visibleItemsInfo.size).coerceAtLeast(1)
                    val f = if (total > 1) (list.firstVisibleItemIndex.toFloat() / maxIndex).coerceIn(0f, 1f) else 0f
                    translationY = travelPx * f
                    this.alpha = alpha
                }
                .padding(end = Space.xs)
                .size(width = 6.dp, height = thumb)
                .background(MaterialTheme.colorScheme.outline, CircleShape),
        )
    }
}

@Composable
private fun levelColors(): Map<LogLevel, Color> {
    val c = MaterialTheme.colorScheme
    return remember(c) {
        mapOf(
            LogLevel.UNKNOWN to c.onSurfaceVariant,
            LogLevel.TRACE to c.outline,
            LogLevel.DEBUG to c.outline,
            LogLevel.INFO to c.onSurface,
            LogLevel.WARN to c.tertiary,
            LogLevel.ERROR to c.error,
            LogLevel.FATAL to c.error,
        )
    }
}
