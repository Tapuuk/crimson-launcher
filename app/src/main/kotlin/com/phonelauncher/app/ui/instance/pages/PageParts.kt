package com.phonelauncher.app.ui.instance.pages

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import com.phonelauncher.app.files.GameFilesProvider
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.icons.Downsample
import com.phonelauncher.app.ui.icons.ImageMemory
import com.phonelauncher.app.ui.components.MenuEntry
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.phonelauncher.content.worlds.ServerIcon
import android.text.format.DateUtils
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.MainFab
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow

/** Decoded images by path, size and modified time, so a grid scrolled back up doesn't decode again. */
private object ImageCache {
    val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    val latestKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

    init {
        ImageMemory.register { cache.evictAll() }
    }
}

/**
 * Decodes [file] off the main thread with its short side at most [maxPx]. Only [cached] images go into the shared
 * cache, so one big image such as a full-screen viewer page can't push out a grid of thumbnails.
 */
@Composable
fun rememberImage(file: File?, maxPx: Int, cached: Boolean = true): ImageBitmap? {
    val pathKey = file?.let { "${it.path}:$maxPx" }
    val initial = remember(pathKey) {
        pathKey?.takeIf { cached }?.let { ImageCache.latestKeys[it] }?.let { ImageCache.cache.get(it)?.asImageBitmap() }
    }
    val state by produceState(initial, pathKey) {
        if (file == null || pathKey == null) {
            value = null
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            if (!cached) return@withContext Downsample.file(file, maxPx)
            val key = "${file.path}:${file.lastModified()}:$maxPx"
            ImageCache.latestKeys[pathKey] = key
            ImageCache.cache.get(key) ?: Downsample.file(file, maxPx)?.also { ImageCache.cache.put(key, it) }
        }
        value = decoded?.asImageBitmap()
    }
    return state
}

/** Decodes a server icon only when its bounds fit [ServerIcon.MAX_SIZE]; call it off the main thread. */
fun decodeIcon(bytes: ByteArray?): ImageBitmap? {
    if (bytes == null || !ServerIcon.fits(bytes)) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..ServerIcon.MAX_SIZE || bounds.outHeight !in 1..ServerIcon.MAX_SIZE) return null
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
}

/** A row's leading image: 40 dp with 12 dp corners, or a tonal glyph when there is none. Pixel art stays sharp. */
@Composable
fun LeadingImage(image: ImageBitmap?, fallback: ImageVector, size: Dp = Scale.RowIcon) {
    if (image == null) {
        IconBadge(fallback, shape = MaterialTheme.shapes.medium, size = size)
    } else {
        Image(
            image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.None,
            modifier = Modifier.size(size).clip(MaterialTheme.shapes.medium),
        )
    }
}

@Composable
fun JoinButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconAction(Icons.Filled.PlayArrow, label, onClick, place = IconPlace.Segment, enabled = enabled)
}

@Composable
fun relativeTime(epochMs: Long): String {
    val now = System.currentTimeMillis()
    if (now - epochMs in 0 until DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.pages_just_now)
    return DateUtils.getRelativeTimeSpanString(epochMs, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

/** A folder inside the instances folder, which is what the Files app sees through [GameFilesProvider]. */
class FolderRef(val instancesDir: File, val dir: File)

/**
 * The Files app's view of [folder], or of its nearest parent that exists: opening a folder never creates it, since a
 * new folder such as datapacks/ would make its page appear.
 */
fun folderIntent(context: Context, folder: FolderRef): Intent {
    val root = folder.instancesDir.canonicalFile
    var dir = folder.dir.canonicalFile
    while (!dir.isDirectory && dir != root) dir = dir.parentFile ?: root
    val id = dir.relativeTo(root).invariantSeparatorsPath.ifEmpty { GameFilesProvider.ROOT_DOC }
    return Intent(Intent.ACTION_VIEW)
        .setDataAndType(DocumentsContract.buildDocumentUri(GameFilesProvider.authority(context), id), DocumentsContract.Document.MIME_TYPE_DIR)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
}

/** Opens [folder] in the Files app; false when nothing on the phone can show it. */
suspend fun openFolder(context: Context, folder: FolderRef): Boolean {
    val intent = withContext(Dispatchers.IO) { folderIntent(context, folder) }
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Opens [folder] from a click, with a snackbar when no app can show folders. */
@Composable
fun rememberOpenFolder(folder: FolderRef, snackbar: SnackbarHostState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.pages_folder_failed)
    return { scope.launch { if (!openFolder(context, folder)) snackbar.showSnackbar(failed) } }
}

/** The page's overflow menu: one ⋮ button holding [entries]. */
@Composable
fun PageOverflow(entries: List<MenuEntry>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(Icons.Filled.MoreVert, stringResource(R.string.pages_more), { open = true })
        ExpressiveMenu(expanded = open, onDismissRequest = { open = false }, entries = entries.map { e -> MenuEntry(e.text, e.icon, e.selected) { open = false; e.onClick() } })
    }
}

/** False while the list scrolls down and true again on scroll up, for a FAB that gets out of the way. */
@Composable
fun rememberFabVisibility(): Pair<NestedScrollConnection, Boolean> {
    var visible by remember { mutableStateOf(true) }
    val thresholdPx = with(LocalDensity.current) { Space.s.toPx() }
    val connection = remember(thresholdPx) {
        var accumulated = 0f
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if ((available.y < 0f && accumulated > 0f) || (available.y > 0f && accumulated < 0f)) {
                    accumulated = 0f
                }
                accumulated += available.y
                if (accumulated < -thresholdPx) {
                    visible = false
                    accumulated = 0f
                } else if (accumulated > thresholdPx) {
                    visible = true
                    accumulated = 0f
                }
                return Offset.Zero
            }
        }
    }
    return connection to visible
}

/** The page's main action, which hides while the list scrolls down. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PageFab(text: String, icon: ImageVector, visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // The expressive extended FAB hides its text from accessibility, so the icon carries the name.
    MainFab(text, icon, onClick, modifier.animateFloatingActionButton(visible = visible, alignment = Alignment.BottomEnd), iconLabel = text)
}

/** One text field and a confirm button, for names. */
@Composable
fun TextDialog(
    title: String,
    label: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    validate: (String) -> String? = { null },
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val trimmed = text.trim()
    val error = validate(trimmed)
    val ok = trimmed.isNotEmpty() && error == null
    BrickDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = {
            BrickField(
                value = text,
                onValueChange = { text = it },
                label = label,
                singleLine = true,
                isError = trimmed.isNotEmpty() && error != null,
                supportingText = error?.takeIf { trimmed.isNotEmpty() },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ok) onConfirm(trimmed) }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { DialogButton(confirm, { onConfirm(trimmed) }, enabled = ok) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = true) {
    BrickDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = { Text(body) },
        confirmButton = { DialogButton(confirm, onConfirm, destructive = destructive) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}
