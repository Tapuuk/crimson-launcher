package com.phonelauncher.app.ui.instance.screenshots

import androidx.compose.animation.AnimatedContent
import com.phonelauncher.app.ui.motion.AppMotion
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.FolderOpen
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.instance.pages.PageOverflow
import com.phonelauncher.app.ui.instance.pages.rememberOpenFolder
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.FocusScreen
import com.phonelauncher.app.ui.components.GamepadDialogKeys
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.InlineIcon
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentInnerCorner
import com.phonelauncher.app.ui.components.SegmentOuterCorner
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.instance.pages.ConfirmDialog
import com.phonelauncher.app.ui.instance.pages.TextDialog
import com.phonelauncher.app.ui.instance.pages.rememberImage
import com.phonelauncher.content.worlds.Screenshot
import java.io.File
import com.phonelauncher.app.ui.components.focusRing
import com.phonelauncher.app.ui.components.pagerKeys

@Composable
fun ScreenshotsContent(vm: ScreenshotsViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    val context = LocalContext.current
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        onPauseOrDispose {}
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            val msg = when (e) {
                is ScreenshotsEvent.Gone -> res.getString(R.string.screenshot_gone, e.name)
                is ScreenshotsEvent.Deleted -> res.getQuantityString(R.plurals.screenshots_deleted, e.count, e.count)
                is ScreenshotsEvent.ShareReady -> if (!shareImages(context, e.files)) res.getString(R.string.screenshots_share_failed) else null
                ScreenshotsEvent.ShareFailed -> res.getString(R.string.screenshots_share_failed)
                is ScreenshotsEvent.Renamed -> res.getString(R.string.screenshot_renamed, e.name)
                is ScreenshotsEvent.NameTaken -> res.getString(R.string.screenshot_name_taken, e.name)
                ScreenshotsEvent.RenameFailed -> res.getString(R.string.screenshot_rename_failed)
                is ScreenshotsEvent.CopyReady -> when {
                    !copyImage(context, e.file) -> res.getString(R.string.screenshot_copy_failed)
                    // Android 13 and later show their own notice for anything copied.
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> res.getString(R.string.screenshot_copied)
                    else -> null
                }
                ScreenshotsEvent.CopyFailed -> res.getString(R.string.screenshot_copy_failed)
            }
            msg?.let { launch { snackbar.showSnackbar(it) } }
        }
    }
    ScreenshotsScreen(
        state,
        snackbar,
        onBack,
        onShare = vm::share,
        onDelete = vm::delete,
        onOpenFolder = rememberOpenFolder(vm.folder, snackbar),
        onRename = vm::rename,
        onCopy = vm::copyImage,
        onShown = vm::shown,
    )
}

// Android 8's clipboard grants read access to a copied content URI as the system, which the system refuses, so no
// other app can paste the image there.
private val CAN_COPY_IMAGE = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

private fun copyImage(context: Context, file: File): Boolean = try {
    val uri = FileProvider.getUriForFile(context, Share.authority(context), file)
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(context.contentResolver, file.nameWithoutExtension, uri))
    true
} catch (e: IllegalArgumentException) {
    false
} catch (e: SecurityException) {
    false
}

private fun shareImages(context: Context, files: List<File>): Boolean = try {
    val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, Share.authority(context), it) })
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }.apply {
        type = "image/png"
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.share_title)))
    true
} catch (e: IllegalArgumentException) {
    false
} catch (e: ActivityNotFoundException) {
    false
}

private enum class ScreenshotsPhase { Loading, Empty, Grid }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ScreenshotsScreen(
    state: ScreenshotsUiState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onShare: (Collection<File>) -> Unit,
    onDelete: (Collection<File>) -> Unit,
    onOpenFolder: () -> Unit = {},
    onRename: (Screenshot, String) -> Unit = { _, _ -> },
    onCopy: (Screenshot) -> Unit = {},
    onShown: (Screenshot) -> Unit = {},
) {
    var selectedPaths by rememberSaveable(stateSaver = listSaver(save = { it.toList() }, restore = { it.toSet() })) { mutableStateOf(emptySet<String>()) }
    var renamingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmPaths by rememberSaveable(stateSaver = listSaver(save = { it.toList() }, restore = { it.toSet() })) { mutableStateOf(emptySet<String>()) }
    val selected = remember(selectedPaths, state.shots) {
        state.shots.map { it.file }.filterTo(mutableSetOf()) { it.path in selectedPaths }
    }
    val renaming = renamingPath?.let { path -> state.shots.firstOrNull { it.file.path == path } }
    val confirm = confirmPaths.takeIf { it.isNotEmpty() }?.let { paths ->
        state.shots.map { it.file }.filter { it.path in paths }.ifEmpty { paths.map(::File) }
    }
    val launchCard = LocalLaunchCardHeight.current
    val selecting = selected.isNotEmpty()
    BackHandler(selecting) { selectedPaths = emptySet() }
    LaunchedEffect(state.shots) {
        selectedPaths = selectedPaths.filterTo(mutableSetOf()) { p -> state.shots.any { it.file.path == p } }
    }
    PageScaffold(
        title = if (selecting) stringResource(R.string.pages_selected, selected.size) else stringResource(R.string.page_screenshots),
        subtitle = state.instanceName.ifEmpty { null }.takeUnless { selecting },
        onBack = if (selecting) ({ selectedPaths = emptySet() }) else onBack,
        snackbarHost = { if (viewing == null) SnackbarHost(snackbar, Modifier.padding(bottom = launchCard)) },
        actions = {
            if (selecting) {
                IconAction(Icons.Filled.SelectAll, stringResource(R.string.pages_select_all), { selectedPaths = state.shots.map { it.file.path }.toSet() })
                val single = selected.singleOrNull()?.let { f -> state.shots.firstOrNull { it.file == f } }
                if (single != null) {
                    IconAction(Icons.Filled.DriveFileRenameOutline, stringResource(R.string.pages_rename), { renamingPath = single.file.path })
                }
                IconAction(Icons.Filled.Share, stringResource(R.string.share), { onShare(selected) })
                IconAction(Icons.Filled.Delete, stringResource(R.string.pages_delete), { confirmPaths = selectedPaths })
            } else {
                PageOverflow(listOf(MenuEntry(stringResource(R.string.pages_open_folder), Icons.Filled.FolderOpen, onClick = onOpenFolder)))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val phase = when {
                state.loading -> ScreenshotsPhase.Loading
                state.shots.isEmpty() -> ScreenshotsPhase.Empty
                else -> ScreenshotsPhase.Grid
            }
            val swap = AppMotion.fadeThrough()
            AnimatedContent(phase, transitionSpec = { swap }, label = "screenshotsPhase", modifier = Modifier.fillMaxSize()) { p ->
                when (p) {
                    ScreenshotsPhase.Loading -> LoadingBox()
                    ScreenshotsPhase.Empty -> EmptyState(Icons.Filled.Image, stringResource(R.string.screenshots_empty_title), stringResource(R.string.screenshots_empty_body))
                    ScreenshotsPhase.Grid -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        val columns = if (maxWidth >= 600.dp) 4 else 3
                        val cellPx = with(LocalDensity.current) { (maxWidth / columns).roundToPx() }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            horizontalArrangement = Arrangement.spacedBy(SegmentGap),
                            verticalArrangement = Arrangement.spacedBy(SegmentGap),
                            contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xxl + launchCard),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(state.shots, key = { _, it -> it.file.path }) { index, shot ->
                                Thumbnail(
                                    shot,
                                    cellPx,
                                    isSelected = shot.file in selected,
                                    corner = cornerFor(index, columns, state.shots.size),
                                    onClick = {
                                        if (selecting) selectedPaths = selectedPaths.toggle(shot.file.path) else viewing = index
                                    },
                                    onLongClick = { selectedPaths = selectedPaths.toggle(shot.file.path) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    viewing?.let { start ->
        Viewer(
            shots = state.shots,
            start = start,
            snackbar = snackbar,
            onDismiss = { viewing = null },
            onShare = { onShare(listOf(it.file)) },
            onDelete = { confirmPaths = setOf(it.file.path) },
            onRename = { renamingPath = it.file.path },
            onCopy = onCopy,
            onShown = onShown,
        )
    }
    renaming?.let { shot ->
        TextDialog(
            title = stringResource(R.string.pages_rename),
            label = stringResource(R.string.screenshot_name),
            initial = shot.file.nameWithoutExtension,
            confirm = stringResource(R.string.pages_rename),
            onConfirm = {
                onRename(shot, it)
                selectedPaths = emptySet()
                renamingPath = null
            },
            onDismiss = { renamingPath = null },
        )
    }
    confirm?.let { files ->
        ConfirmDialog(
            title = stringResource(R.string.pages_delete_title, files.singleOrNull()?.nameWithoutExtension ?: stringResource(R.string.pages_selected, files.size).lowercase()),
            body = stringResource(R.string.screenshots_delete_body),
            confirm = stringResource(R.string.pages_delete),
            onConfirm = {
                onDelete(files)
                selectedPaths = emptySet()
                if (viewing != null && state.shots.size <= 1) viewing = null
                confirmPaths = emptySet()
            },
            onDismiss = { confirmPaths = emptySet() },
        )
    }
}

private fun Set<String>.toggle(path: String) = if (path in this) this - path else this + path

/** The grid reads as one rounded block: only its four outer cells get the big corners. */
private fun cornerFor(index: Int, columns: Int, count: Int): RoundedCornerShape {
    val big = SegmentOuterCorner
    val small = SegmentInnerCorner
    val lastRowStart = ((count - 1) / columns) * columns
    return RoundedCornerShape(
        topStart = if (index == 0) big else small,
        topEnd = if (index == columns - 1 || (count < columns && index == count - 1)) big else small,
        bottomStart = if (index == lastRowStart) big else small,
        bottomEnd = if (index == count - 1) big else small,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Thumbnail(shot: Screenshot, sizePx: Int, isSelected: Boolean, corner: RoundedCornerShape, onClick: () -> Unit, onLongClick: () -> Unit) {
    val image = rememberImage(shot.file, sizePx)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(corner)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .focusRing(corner)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics {
                contentDescription = shot.file.nameWithoutExtension
                selected = isSelected
            },
    ) {
        image?.let {
            Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().padding(if (isSelected) Space.s else 0.dp).clip(if (isSelected) MaterialTheme.shapes.medium else corner))
        }
        if (isSelected) {
            Icon(
                Icons.Filled.CheckCircle,
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopStart).padding(Space.xs).background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Viewer(
    shots: List<Screenshot>,
    start: Int,
    snackbar: SnackbarHostState,
    onDismiss: () -> Unit,
    onShare: (Screenshot) -> Unit,
    onDelete: (Screenshot) -> Unit,
    onRename: (Screenshot) -> Unit,
    onCopy: (Screenshot) -> Unit,
    onShown: (Screenshot) -> Unit,
) {
    if (shots.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, shots.lastIndex)) { shots.size }
        GamepadDialogKeys()
        FocusRingHost { FocusScreen(active = true) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, key = { shots[it].file.path }, modifier = Modifier.fillMaxSize().pagerKeys(pager)) { page ->
                val image = rememberImage(shots[page].file, 2048, cached = false)
                LaunchedEffect(shots[page].file) { onShown(shots[page]) }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    image?.let { Image(it, shots[page].file.nameWithoutExtension, contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxWidth()) }
                }
            }
            val current = shots.getOrNull(pager.currentPage)
            Surface(color = Color.Black.copy(alpha = 0.5f), contentColor = Color.White, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                        .padding(horizontal = Space.xs, vertical = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    InlineIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), onDismiss, tint = Color.White)
                    Text(
                        stringResource(R.string.screenshot_counter, pager.currentPage + 1, shots.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = Space.s),
                    )
                    if (CAN_COPY_IMAGE) {
                        InlineIcon(Icons.Filled.ContentCopy, stringResource(R.string.screenshot_copy_image), { current?.let(onCopy) }, tint = Color.White)
                    }
                    InlineIcon(Icons.Filled.DriveFileRenameOutline, stringResource(R.string.pages_rename), { current?.let(onRename) }, tint = Color.White)
                    InlineIcon(Icons.Filled.Share, stringResource(R.string.share), { current?.let(onShare) }, tint = Color.White)
                    InlineIcon(Icons.Filled.Delete, stringResource(R.string.pages_delete), { current?.let(onDelete) }, tint = Color.White)
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
        } }
    }
}
