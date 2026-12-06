package com.phonelauncher.app.ui.settings.skins

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.LoadingBox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickChip
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.LocalSkinTextures
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SkinPreview
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.instance.pages.ConfirmDialog
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.settings.accounts.accountErrorText
import com.phonelauncher.core.model.Cape
import com.phonelauncher.core.model.SkinRender
import com.phonelauncher.core.model.SkinVariant
import com.phonelauncher.app.ui.components.focusRing

class SkinsActions(
    val onBack: () -> Unit,
    val onPickFile: () -> Unit,
    val onImportLink: (String) -> Unit,
    val onImportUser: (String) -> Unit,
    val onVariant: (SkinVariant) -> Unit,
    val onCape: (String?) -> Unit,
    val onReset: () -> Unit,
    val onUse: (LibraryItem) -> Unit,
    val onRemove: (LibraryItem) -> Unit,
    val onRename: (LibraryItem, String) -> Unit,
    val onDraftVariant: (SkinVariant) -> Unit,
    val onConfirmDraft: () -> Unit,
    val onDismissDraft: () -> Unit,
    val onRetry: () -> Unit,
)

@Composable
fun SkinsRoute(vm: SkinsViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            snackbar.showSnackbar(
                when (e) {
                    SkinsEvent.Uploaded -> res.getString(if (vm.state.value.offline) R.string.skins_saved else R.string.skins_uploaded)
                    SkinsEvent.Reset -> res.getString(R.string.skins_reset_done)
                    SkinsEvent.NotASkin -> res.getString(R.string.skins_not_a_skin)
                    SkinsEvent.BadLink -> res.getString(R.string.skins_bad_link)
                    SkinsEvent.BadName -> res.getString(R.string.skins_bad_name)
                    SkinsEvent.NoSuchPlayer -> res.getString(R.string.skins_no_such_player)
                    SkinsEvent.PlayerHasNoSkin -> res.getString(R.string.skins_player_has_no_skin)
                    SkinsEvent.NotSaved -> res.getString(R.string.skins_not_saved)
                    is SkinsEvent.Failed -> accountErrorText(res, e.error)
                },
            )
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let(vm::pickFile) }
    SkinsScreen(
        state, snackbar,
        SkinsActions(
            onBack, { pick.launch(arrayOf("image/png")) }, vm::importLink, vm::importUser, vm::setVariant, vm::setCape, vm::reset, vm::use, vm::remove, vm::rename,
            vm::setDraftVariant, vm::confirmDraft, vm::dismissDraft, vm::retry,
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SkinsScreen(state: SkinsUiState, snackbar: SnackbarHostState, actions: SkinsActions) {
    var linkDialog by rememberSaveable { mutableStateOf(false) }
    var userDialog by rememberSaveable { mutableStateOf(false) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    val renaming = renamingId?.let { id -> state.library.firstOrNull { it.skin.id == id } }
    val removing = removingId?.let { id -> state.library.firstOrNull { it.skin.id == id } }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    PageScaffold(
        title = stringResource(R.string.skins_title),
        subtitle = state.account?.username,
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        val phase = when {
            !(state.loading || state.failed) -> SkinsPhase.Ready
            state.failed -> SkinsPhase.Error
            else -> SkinsPhase.Loading
        }
        AnimatedContent(
            targetState = phase,
            transitionSpec = { swap },
            label = "skinsPhase",
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) { shown ->
            val profile = state.profile
            if (shown != SkinsPhase.Ready) {
                if (shown == SkinsPhase.Loading) {
                    LoadingBox()
                } else {
                    val message = when {
                        state.accountMissing -> stringResource(R.string.skins_account_missing)
                        state.loadError != null -> accountErrorText(LocalResources.current, state.loadError)
                        else -> stringResource(R.string.error_title)
                    }
                    if (state.accountMissing) {
                        EmptyState(
                            Icons.Filled.Warning,
                            stringResource(R.string.error_title),
                            message,
                            actionLabel = stringResource(R.string.back),
                            onAction = actions.onBack,
                        )
                    } else {
                        ErrorState(message, actions.onRetry)
                    }
                }
                return@AnimatedContent
            }
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
            ) {
                item("preview") {
                    Box(with(AppMotion) { itemPlacement() }) {
                        PreviewCard(state.current, state.hasSkin, state.previewFailed, state.busy, actions.onRetry, !state.offline)
                    }
                }
                if (state.hasSkin) {
                    item("model") {
                        Box(with(AppMotion) { itemPlacement() }) {
                            ConnectedChoice(
                                options = listOf(
                                    Choice(SkinVariant.CLASSIC, stringResource(R.string.skins_classic)),
                                    Choice(SkinVariant.SLIM, stringResource(R.string.skins_slim)),
                                ),
                                selected = state.variant,
                                onSelect = actions.onVariant,
                                enabled = !state.busy,
                                modifier = Modifier.padding(vertical = Space.xs),
                            )
                        }
                    }
                }
                group(
                    "skin", { stringResource(R.string.skins_skin) },
                    rows = buildList {
                        add(GroupRow("file") { seg -> ActionRow(seg, Icons.Filled.Image, stringResource(R.string.skins_import_file), !state.busy, primary = true, onClick = actions.onPickFile) })
                        if (!state.offline) add(GroupRow("link") { seg -> ActionRow(seg, Icons.Filled.Link, stringResource(R.string.skins_import_link), !state.busy) { linkDialog = true } })
                        if (!state.offline) add(GroupRow("user") { seg -> ActionRow(seg, Icons.Filled.PersonSearch, stringResource(R.string.skins_import_user), !state.busy) { userDialog = true } })
                        if (state.hasSkin) add(
                            GroupRow("reset") { seg ->
                                ActionRow(
                                    seg, Icons.AutoMirrored.Filled.Undo,
                                    stringResource(if (state.offline) R.string.skins_remove_local else R.string.skins_reset),
                                    !state.busy, onClick = { confirmReset = true },
                                )
                            },
                        )
                        if (state.offline) add(
                            GroupRow("offline") { seg ->
                                SegmentedRow(
                                    seg, stringResource(R.string.skins_offline_title),
                                    body = stringResource(R.string.skins_offline_short_body),
                                    leading = { IconBadge(Icons.Filled.Info) },
                                )
                            },
                        )
                    },
                )
                if (state.library.isNotEmpty()) group(
                    "library", { stringResource(R.string.skins_library) },
                    rows = listOf(GroupRow("shelf") { seg -> LibraryShelf(seg, state, actions, onRemove = { removingId = it.skin.id }) { renamingId = it.skin.id } }),
                )
                if (profile != null && profile.capes.isNotEmpty()) group(
                    "cape", { stringResource(R.string.skins_cape) },
                    rows = listOf(GroupRow("none") { seg ->
                        CapeRow(seg, null, profile.activeCapeId == null, !state.busy) { actions.onCape(null) }
                    }) + profile.capes.map { cape ->
                        GroupRow(cape.id) { seg -> CapeRow(seg, cape, profile.activeCapeId == cape.id, !state.busy) { actions.onCape(cape.id) } }
                    },
                )
            }
        }
    }
    if (linkDialog) FetchDialog(
        Icons.Filled.Link, R.string.skins_import_link, R.string.skins_link_body, R.string.skins_link_label, KeyboardType.Uri,
        onDismiss = { linkDialog = false },
    ) { linkDialog = false; actions.onImportLink(it) }
    if (userDialog) FetchDialog(
        Icons.Filled.PersonSearch, R.string.skins_import_user, R.string.skins_user_body, R.string.skins_user_label, KeyboardType.Ascii,
        onDismiss = { userDialog = false },
    ) { userDialog = false; actions.onImportUser(it) }
    state.draft?.let { DraftDialog(it, state.offline, actions) }
    removing?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.skins_remove_title, item.skin.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.skins_unnamed)),
            body = stringResource(R.string.skins_remove_body),
            confirm = stringResource(R.string.skins_remove_confirm),
            onConfirm = { removingId = null; actions.onRemove(item) },
            onDismiss = { removingId = null },
        )
    }
    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(if (state.offline) R.string.skins_remove_local_confirm_title else R.string.skins_reset_confirm_title),
            body = stringResource(if (state.offline) R.string.skins_remove_local_confirm_body else R.string.skins_reset_confirm_body),
            confirm = stringResource(if (state.offline) R.string.skins_remove_local else R.string.skins_reset),
            onConfirm = { confirmReset = false; actions.onReset() },
            onDismiss = { confirmReset = false },
        )
    }
    renaming?.let { item -> RenameDialog(item.skin.name.orEmpty(), onDismiss = { renamingId = null }) { renamingId = null; actions.onRename(item, it) } }
}

/** The current skin from the front and the back, big and unsmoothed, with the cape or elytra on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreviewCard(preview: SkinPreview?, hasSkin: Boolean, previewFailed: Boolean, busy: Boolean, onRetry: () -> Unit, canRetry: Boolean) {
    var elytra by rememberSaveable { mutableStateOf(false) }
    BrickCard(Modifier.padding(vertical = Space.s)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                preview != null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                        Figure(preview.front, stringResource(R.string.skins_front), 96.dp)
                        val elytraBack = preview.elytraBack
                        // Room for the wings from the start, so the front doesn't move when they show.
                        Box(Modifier.width(if (elytraBack != null) 96.dp * SkinRender.ELYTRA_WIDTH / SkinRender.WIDTH else 96.dp), contentAlignment = Alignment.Center) {
                            Figure(if (elytra && elytraBack != null) elytraBack else preview.capeBack ?: preview.back, stringResource(R.string.skins_back), 96.dp)
                        }
                    }
                    if (preview.elytraBack != null) {
                        BrickChip(stringResource(R.string.skins_elytra), selected = elytra, onClick = { elytra = !elytra }, place = IconPlace.Segment)
                    }
                }
                hasSkin && !previewFailed -> Box(Modifier.height(220.dp), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    IconBadge(if (previewFailed) Icons.Filled.Warning else Icons.Filled.Checkroom)
                    Text(
                        stringResource(if (previewFailed) R.string.skins_preview_failed else R.string.skins_none),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    if (previewFailed && canRetry) {
                        SecondaryButton(stringResource(R.string.try_again), onRetry, enabled = !busy)
                    }
                }
            }
            if (busy && (preview != null || !hasSkin || previewFailed)) LoadingIndicator(Modifier.align(Alignment.TopEnd))
        }
    }
}

/** [width] is a 16-pixel-wide player's; wider views, like one with elytra, keep the same pixel size. */
@Composable
private fun Figure(image: ImageBitmap, label: String, width: Dp) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Image(image, label, filterQuality = FilterQuality.None, modifier = Modifier.size(width * image.width / SkinRender.WIDTH, width * 2))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ActionRow(seg: Seg, icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, enabled: Boolean, primary: Boolean = false, onClick: () -> Unit) {
    SegmentedRow(
        seg, title,
        leading = {
            if (primary) IconBadge(icon, container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer)
            else IconBadge(icon)
        },
        onClick = onClick,
        enabled = enabled,
    )
}

/** Skins used before, newest first; tap to wear one again, long-press to rename or delete it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
private fun LibraryShelf(seg: Seg, state: SkinsUiState, actions: SkinsActions, onRemove: (LibraryItem) -> Unit, onRename: (LibraryItem) -> Unit) {
    SegmentedBox(seg, contentPadding = PaddingValues(vertical = Space.l)) {
        LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            items(state.library, key = { it.skin.id }) { item ->
                val current = item.skin.id == state.currentId
                var menu by remember { mutableStateOf(false) }
                val name = item.skin.name
                val label = name ?: stringResource(if (item.skin.variant == SkinVariant.SLIM) R.string.skins_slim else R.string.skins_classic)
                val renameLabel = stringResource(R.string.skins_rename)
                val removeLabel = stringResource(R.string.skins_remove_from_library)
                Box {
                    Surface(
                        color = if (current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.large,
                        border = if (current) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                        modifier = Modifier
                            .semantics {
                                role = Role.Button
                                selected = current
                                contentDescription = label
                                customActions = listOf(
                                    CustomAccessibilityAction(renameLabel) { onRename(item); true },
                                    CustomAccessibilityAction(removeLabel) { onRemove(item); true },
                                )
                            }
                            .focusRing(MaterialTheme.shapes.large)
                            .combinedClickable(enabled = !state.busy, onLongClick = { menu = true }) { if (!current) actions.onUse(item) },
                    ) {
                        Box {
                            val front = item.front
                            Column(Modifier.width(60.dp).padding(vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(32.dp, 64.dp)) {
                                    if (front != null) Image(front, null, filterQuality = FilterQuality.None, modifier = Modifier.fillMaxSize())
                                }
                                if (name != null) Text(
                                    name,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = Space.xs, end = Space.xs, top = Space.xs),
                                )
                            }
                            // Sits beside the head, above where the arms start.
                            if (current) Surface(
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                shape = CircleShape,
                                modifier = Modifier.align(Alignment.TopEnd).padding(Space.xs).size(18.dp),
                            ) {
                                Icon(Icons.Filled.Check, null, modifier = Modifier.padding(3.dp))
                            }
                        }
                    }
                    ExpressiveMenu(
                        expanded = menu,
                        onDismissRequest = { menu = false },
                        entries = listOfNotNull(
                            MenuEntry(stringResource(R.string.skins_use)) { menu = false; actions.onUse(item) }.takeIf { !current },
                            MenuEntry(stringResource(R.string.skins_rename), Icons.Filled.Edit) { menu = false; onRename(item) },
                            // Minecraft still wears it, so a Microsoft account would only get it back, without its name.
                            MenuEntry(stringResource(R.string.skins_remove_from_library), Icons.Filled.Delete) { menu = false; onRemove(item) }
                                .takeIf { state.offline || !current },
                        ),
                    )
                }
            }
        }
        Text(
            stringResource(R.string.skins_library_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Space.l, end = Space.l, top = Space.m),
        )
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable(current) { mutableStateOf(current) }
    BrickDialog(
        onDismissRequest = onDismiss,
        icon = Icons.Filled.Edit,
        title = stringResource(R.string.skins_rename_title),
        text = {
            BrickField(
                value = text,
                onValueChange = { text = it.take(SkinLibrary.MAX_NAME) },
                singleLine = true,
                label = stringResource(R.string.skins_name_label),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave(text) }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { DialogButton(stringResource(R.string.save), { onSave(text) }) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

@Composable
private fun FetchDialog(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, body: Int, label: Int, keyboard: KeyboardType,
    onDismiss: () -> Unit, onFetch: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    BrickDialog(
        onDismissRequest = onDismiss,
        icon = icon,
        title = stringResource(title),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Text(stringResource(body))
                BrickField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = stringResource(label),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) onFetch(text) }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.skins_fetch), { onFetch(text) }, enabled = text.isNotBlank()) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

/** The skin about to be worn, with the model to wear it with; the arms decide the first guess. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DraftDialog(draft: SkinDraft, offline: Boolean, actions: SkinsActions) {
    BrickDialog(
        onDismissRequest = actions.onDismissDraft,
        title = stringResource(if (offline) R.string.skins_use_title else R.string.skins_upload_title),
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
                    Figure(draft.preview.front, stringResource(R.string.skins_front), 64.dp)
                    Figure(draft.preview.back, stringResource(R.string.skins_back), 64.dp)
                }
                ConnectedChoice(
                    options = listOf(
                        Choice(SkinVariant.CLASSIC, stringResource(R.string.skins_classic)),
                        Choice(SkinVariant.SLIM, stringResource(R.string.skins_slim)),
                    ),
                    selected = draft.variant,
                    onSelect = actions.onDraftVariant,
                )
                if (!offline) Text(stringResource(R.string.skins_upload_body), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { DialogButton(stringResource(if (offline) R.string.skins_use else R.string.skins_upload), actions.onConfirmDraft) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), actions.onDismissDraft) },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CapeRow(seg: Seg, cape: Cape?, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val textures = LocalSkinTextures.current
    var art by remember(cape?.url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(cape?.url, textures) { art = cape?.url?.takeIf { it.isNotEmpty() }?.let { textures?.capeFront(it) } }
    SegmentedPickRow(
        seg = seg,
        selected = active,
        onClick = onClick,
        headline = { Text(cape?.name ?: stringResource(R.string.skins_no_cape)) },
        leading = {
            val image = art
            Box(Modifier.size(Scale.RowIcon), contentAlignment = Alignment.Center) {
                when {
                    image != null -> Image(image, null, filterQuality = FilterQuality.None, modifier = Modifier.size(25.dp, 40.dp))
                    cape == null -> IconBadge(Icons.Filled.Block)
                    else -> IconBadge(Icons.Filled.Checkroom)
                }
            }
        },
        enabled = enabled,
        modifier = Modifier.semantics {
            role = Role.RadioButton
            selected = active
        },
    )
}

private enum class SkinsPhase { Loading, Error, Ready }
