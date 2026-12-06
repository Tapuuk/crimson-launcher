package com.phonelauncher.app.ui.create

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.core.model.VersionType
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.BrickSheet
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.rememberHideAndRun
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.LoaderArt
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.home.ChangeGroupDialog
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SignInToDownload
import com.phonelauncher.app.ui.components.TaskProgress
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.work.fraction
import com.phonelauncher.app.ui.text.stepText
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.app.ui.browse.sourceName
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Inventory2
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import com.phonelauncher.app.ui.icons.IconHooks
import com.phonelauncher.app.ui.icons.IconPickerSheet
import com.phonelauncher.app.ui.icons.InstanceIconView
import com.phonelauncher.app.ui.icons.PixelIcons
import com.phonelauncher.app.ui.icons.iconShape
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CreateInstanceRoute(
    vm: CreateInstanceViewModel,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    onSignIn: () -> Unit,
    onModpacks: (ModSource) -> Unit = {},
    onImport: (() -> Unit)? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val savedIcons by vm.savedIcons.collectAsStateWithLifecycle()
    LaunchedEffect(state.finishedId) { state.finishedId?.let(onCreated) }
    CreateInstanceScreen(
        state = state,
        onBack = onBack,
        onVersion = vm::pickVersion,
        onVersionType = vm::toggleVersionType,
        onLoader = vm::pickLoader,
        onLoaderVersion = vm::pickLoaderVersion,
        onName = vm::setName,
        onGroup = vm::setGroup,
        onIcon = IconHooks(
            onPick = { _, key -> vm.setIcon(key) },
            onImage = { _, uri -> vm.setIconImage(uri) },
            onFrame = { _, frame -> vm.setIconFrame(frame) },
            onDeleteSaved = vm::deleteSavedIcon,
            onRefreshSaved = vm::refreshSavedIcons,
            savedIcons = savedIcons,
        ),
        onCreate = vm::create,
        onCancel = vm::cancel,
        onRetry = vm::loadVersions,
        onRetryLoader = vm::retryLoaderVersions,
        onSignIn = onSignIn,
        modpackSources = vm.modpackSources,
        onModpacks = onModpacks,
        onImport = onImport,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun CreateInstanceScreen(
    state: CreateUiState,
    onBack: () -> Unit,
    onVersion: (String) -> Unit,
    onVersionType: (VersionType) -> Unit,
    onLoader: (Loader) -> Unit,
    onLoaderVersion: (String?) -> Unit,
    onName: (String) -> Unit,
    onCreate: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRetryLoader: () -> Unit = {},
    onSignIn: () -> Unit = {},
    modpackSources: List<ModSource> = emptyList(),
    onModpacks: (ModSource) -> Unit = {},
    onImport: (() -> Unit)? = null,
    onGroup: (String?) -> Unit = {},
    onIcon: IconHooks = IconHooks({ _, _ -> }, { _, _ -> }),
) {
    PageScaffold(title = stringResource(R.string.create_title), onBack = onBack) { padding ->
        val phase = when {
            state.needsSignIn && !state.installing -> CreatePhase.SignIn
            state.loadingVersions && state.versions.isEmpty() -> CreatePhase.Loading
            state.versions.isEmpty() && state.error != null -> CreatePhase.Error
            else -> CreatePhase.Form
        }
        val swap = AppMotion.fadeThrough()
        AnimatedContent(phase, transitionSpec = { swap }, label = "createPhase", modifier = Modifier.fillMaxSize().padding(padding)) { p ->
            when (p) {
                CreatePhase.SignIn -> SignInToDownload(onSignIn, offlineUnlocked = state.offlineUnlocked)
                CreatePhase.Loading -> LoadingBox(label = stringResource(R.string.create_loading_versions))
                CreatePhase.Error -> ErrorState(stringResource(R.string.create_versions_error), onRetry)
                CreatePhase.Form -> Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .padding(bottom = LocalLaunchCardHeight.current)
                        .padding(horizontal = PageMargin, vertical = Space.s),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                ) {
                val enabled = !state.installing
                ModpackSources(modpackSources, enabled, onModpacks, onImport)
                GroupHeader(stringResource(R.string.create_version), first = modpackSources.isEmpty() && onImport == null)
                MenuRow(
                    seg = Seg.Single,
                    value = state.version.orEmpty(),
                    label = stringResource(R.string.create_version),
                    options = remember(state.versions) { state.versions.map { it.id to it.id } },
                    selected = state.version.orEmpty(),
                    onPick = { it?.let(onVersion) },
                    enabled = enabled,
                    leading = { LoaderArt(Loader.VANILLA, size = Scale.RowIcon) },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalArrangement = Arrangement.spacedBy(Space.s),
                    modifier = Modifier.padding(top = Space.s),
                ) {
                    versionFilters.forEach { (type, label) ->
                        BrickChip(
                            label = stringResource(label),
                            selected = type in state.versionTypes,
                            onClick = { onVersionType(type) },
                            enabled = enabled,
                        )
                    }
                }

                GroupHeader(stringResource(R.string.create_loader))
                Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                    Loader.entries.forEachIndexed { i, loader ->
                        val picked = loader == state.loader
                        val label = if (loader == Loader.VANILLA) stringResource(R.string.create_loader_none) else loaderName(loader)
                        SegmentedPickRow(
                            seg = Seg(i, Loader.entries.size),
                            selected = picked,
                            onClick = { onLoader(loader) },
                            enabled = enabled,
                            leading = { LoaderArt(loader, size = Scale.RowIcon) },
                            headline = { Text(label, style = if (picked) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium) },
                        )
                    }
                }
                if (state.loader != Loader.VANILLA && state.loaderError) {
                    NoticeCard(
                        Icons.Filled.Warning,
                        stringResource(R.string.create_loader_error, loaderName(state.loader)),
                        Modifier.padding(top = Space.s),
                        tone = Tone.Error,
                        actions = { SecondaryButton(onRetryLoader) { Text(stringResource(R.string.try_again)) } },
                    )
                }
                if (state.loader != Loader.VANILLA && state.loaderVersions.isNotEmpty()) {
                    val auto = stringResource(R.string.auto_value, state.autoLoaderVersion.orEmpty())
                    val label = stringResource(R.string.create_loader_version, loaderName(state.loader))
                    Spacer(Modifier.size(Space.s))
                    MenuRow(
                        seg = Seg.Single,
                        value = state.loaderVersion ?: auto,
                        label = label,
                        options = remember(state.loaderVersions, auto) { listOf<Pair<String?, String>>(null to auto) + state.loaderVersions.map { it to it } },
                        selected = state.loaderVersion,
                        onPick = onLoaderVersion,
                        enabled = enabled,
                        showLabel = true,
                        leading = { LoaderArt(state.loader, size = Scale.RowIcon) },
                    )
                }

                GroupHeader(stringResource(R.string.create_name))
                BrickField(
                    value = state.name,
                    onValueChange = onName,
                    label = stringResource(R.string.create_name),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )

                GroupHeader(stringResource(R.string.instance_group))
                var pickGroup by rememberSaveable { mutableStateOf(false) }
                SegmentedRow(
                    seg = Seg(0, 1),
                    headline = { Text(state.group ?: stringResource(R.string.group_none)) },
                    leading = { IconBadge(Icons.Filled.Folder) },
                    trailing = { Icon(Icons.Filled.UnfoldMore, contentDescription = null) },
                    onClick = { pickGroup = true },
                    enabled = enabled,
                )
                if (pickGroup) {
                    ChangeGroupDialog(
                        current = state.group,
                        groups = state.groups,
                        title = stringResource(R.string.instance_group),
                        onPick = {
                            onGroup(it)
                            pickGroup = false
                        },
                        onDismiss = { pickGroup = false },
                    )
                }
                GroupHeader(stringResource(R.string.instance_icon))
                var pickIcon by rememberSaveable { mutableStateOf(false) }
                val image = state.iconImage
                SegmentedRow(
                    seg = Seg.Single,
                    headline = {
                        Text(
                            when {
                                image != null || InstanceIcon.isFile(state.icon) -> stringResource(R.string.icon_custom)
                                else -> PixelIcons.byKey(state.icon)?.let { stringResource(it.label) } ?: stringResource(R.string.icon_default)
                            },
                        )
                    },
                    leading = {
                        if (image != null) PickedImage(image, Scale.RowIcon, state.loader, state.iconFrame)
                        else InstanceIconView("", state.icon, state.loader, Scale.RowIcon, frame = state.iconFrame)
                    },
                    trailing = { Icon(Icons.Filled.UnfoldMore, contentDescription = null) },
                    onClick = { pickIcon = true },
                    enabled = enabled,
                )
                if (pickIcon) {
                    val draft = Instance(
                        id = "",
                        name = state.name,
                        minecraftVersion = state.version.orEmpty(),
                        loader = state.loader,
                        createdAtEpochMs = 0,
                        icon = if (image != null) "" else state.icon,
                        iconFrame = state.iconFrame,
                    )
                    IconPickerSheet(draft, onIcon, onDismiss = { pickIcon = false })
                }
                if (state.error != null) {
                    val noSpace = state.noSpace
                    Spacer(Modifier.size(Space.s))
                    NoticeCard(
                        icon = Icons.Filled.ErrorOutline,
                        title = if (noSpace != null) stringResource(R.string.install_no_space, formatBytes(noSpace.first), formatBytes(noSpace.second))
                        else stringResource(R.string.create_install_error),
                        tone = Tone.Error,
                    )
                }
                Spacer(Modifier.size(Space.l))
                val swap = AppMotion.fadeThrough()
                AnimatedContent(targetState = state.installing, transitionSpec = { swap }, label = "createAction") { installing ->
                    if (installing) {
                        val p = state.progress
                        TaskProgress(
                            title = stringResource(R.string.create_installing),
                            step = p?.stepText(),
                            progress = p?.fraction(),
                            onCancel = onCancel,
                        )
                    } else {
                        MainButton(
                            stringResource(R.string.create_button),
                            onCreate,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = state.canCreate,
                        )
                    }
                }
            }
        }
        }
    }
}

private enum class CreatePhase { SignIn, Loading, Error, Form }

@Composable
private fun ModpackSources(sources: List<ModSource>, enabled: Boolean, onOpen: (ModSource) -> Unit, onImport: (() -> Unit)?) {
    val rows = sources.size + if (onImport != null) 1 else 0
    if (rows == 0) return
    GroupHeader(stringResource(R.string.add_instance_modpacks), first = true)
    if (onImport != null) {
        SegmentedRow(
            seg = Seg(0, rows),
            title = stringResource(R.string.home_add_import),
            body = stringResource(R.string.add_instance_import_body),
            leading = { IconBadge(Icons.Filled.FolderZip) },
            trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            onClick = onImport,
            enabled = enabled,
        )
    }
    sources.forEachIndexed { i, source ->
        SegmentedRow(
            seg = Seg(i + rows - sources.size, rows),
            title = sourceName(source),
            leading = { IconBadge(Icons.Filled.Inventory2) },
            trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            onClick = { onOpen(source) },
            enabled = enabled,
        )
    }
}

/** A group row that opens a bottom sheet of choices; it shows the picked value as its title. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T> MenuRow(
    seg: Seg,
    value: String,
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onPick: (T) -> Unit,
    enabled: Boolean,
    showLabel: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    searchable: Boolean = options.size > SEARCH_FROM,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SegmentedRow(
        seg = seg,
        headline = { Text(value, style = MaterialTheme.typography.titleMediumEmphasized) },
        supporting = if (showLabel) ({ Text(label) }) else null,
        leading = leading,
        trailing = { Icon(Icons.Filled.UnfoldMore, contentDescription = null) },
        onClick = { open = true },
        enabled = enabled,
    )
    if (!open) return
    BrickSheet(onDismissRequest = { open = false }, title = label, skipPartiallyExpanded = searchable, scrollable = false) {
        val hideAndRun = rememberHideAndRun()
        var query by rememberSaveable { mutableStateOf("") }
        if (searchable) {
            BrickField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.create_search_versions),
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val shown = remember(options, query) { options.matching(query) }
        if (shown.isEmpty()) {
            Text(stringResource(R.string.create_search_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = shown.indexOfFirst { it.first == selected }.coerceAtLeast(0))
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(SegmentGap), modifier = Modifier.weight(1f, fill = false)) {
            itemsIndexed(shown, key = { _, o -> o.second }) { i, (key, text) ->
                val picked = key == selected
                SegmentedPickRow(
                    seg = Seg(i, shown.size),
                    selected = picked,
                    headline = { Text(text, style = if (picked) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium) },
                    onClick = { hideAndRun { onPick(key) } },
                )
            }
        }
    }
}

private const val SEARCH_FROM = 12

/** Entries whose text contains [query], ignoring case and spaces, those that start with it first; all of them for a blank query. */
internal fun <T> List<Pair<T, String>>.matching(query: String): List<Pair<T, String>> {
    val q = query.trim()
    if (q.isEmpty()) return this
    val (starts, inside) = filter { it.second.contains(q, ignoreCase = true) }.partition { it.second.startsWith(q, ignoreCase = true) }
    return starts + inside
}

private val versionFilters = listOf(
    VersionType.RELEASE to R.string.create_filter_releases,
    VersionType.SNAPSHOT to R.string.create_show_snapshots,
    VersionType.OLD_BETA to R.string.create_filter_betas,
    VersionType.OLD_ALPHA to R.string.create_filter_alphas,
    VersionType.EXPERIMENT to R.string.create_filter_experiments,
)

/** The image picked for a new instance's icon, before it is copied into the instance. */
@Composable
private fun PickedImage(uri: Uri, size: Dp, loader: Loader, frame: com.phonelauncher.core.model.IconFrame?) {
    val context = LocalContext.current
    val shape = com.phonelauncher.app.ui.components.instanceFrameShape(frame, loader, size)
    val image by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    val img = image
    if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
    else Box(Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
}
