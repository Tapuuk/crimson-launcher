package com.phonelauncher.app.ui.instance.modpack

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.motion.AppMotion
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.ExpressiveMenu
import com.phonelauncher.app.ui.components.GroupGap
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainFab
import com.phonelauncher.app.ui.components.MenuEntry
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SignInToDownload
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.TaskProgress
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.modpack.packChangeWarnings
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.stepText
import com.phonelauncher.app.work.fraction
import com.phonelauncher.content.modpack.PackVersion
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource

@Composable
fun ModpackRoute(vm: ModpackViewModel, onBack: () -> Unit, onSignIn: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.clearSignInNeeded() else resumedBefore = true
        onPauseOrDispose {}
    }
    LaunchedEffect(state.result, state.resultId) {
        val r = state.result ?: return@LaunchedEffect
        snackbar.showSnackbar(
            when (r) {
                is UpdateResult.Done -> listOfNotNull(
                    if (r.turnedOff.isEmpty()) {
                        res.getString(R.string.modpack_updated, r.version)
                    } else {
                        res.getString(R.string.modpack_updated_turned_off, r.version, r.turnedOff.joinToString(", "))
                    },
                    r.deleted.takeIf { it.isNotEmpty() }?.let { gone ->
                        val names = gone.take(MAX_NAMED).joinToString(", ") { it.substringAfterLast('/') }
                        if (gone.size > MAX_NAMED) res.getString(R.string.modpack_update_removed_more, names, gone.size - MAX_NAMED)
                        else res.getString(R.string.modpack_update_removed, names)
                    },
                ).joinToString(" ")
                UpdateResult.BackNextUpdate -> res.getString(R.string.modpack_left_out_next_update)
                is UpdateResult.Failed -> if (r.message.isBlank()) res.getString(R.string.modpack_update_failed_plain) else res.getString(R.string.modpack_update_failed, r.message)
                is UpdateResult.DownloadFailed -> res.getString(if (r.tooLarge) R.string.import_link_too_large else R.string.import_link_failed)
            },
        )
        vm.dismissResult()
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> vm.askFile(uri?.toString()) }
    ModpackScreen(
        state = state,
        onBack = onBack,
        snackbar = snackbar,
        actions = ModpackPageActions(
            onPick = vm::pick,
            onAskUpdate = vm::askUpdate,
            onUpdateFromFile = { pickFile.launch(arrayOf("application/zip", "application/x-modrinth-modpack+zip", "application/octet-stream")) },
            onBringBack = vm::bringBackLeftOut,
            onLink = vm::fromLink,
            onLinkEdited = vm::dismissLinkProblem,
            onConfirm = vm::update,
            onDismiss = vm::dismissConfirm,
            onCancel = vm::cancel,
            onSignIn = onSignIn,
            onRetry = vm::load,
        ),
    )
}

class ModpackPageActions(
    val onPick: (PackVersion) -> Unit,
    val onAskUpdate: () -> Unit,
    val onUpdateFromFile: () -> Unit,
    val onBringBack: () -> Unit,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
    val onCancel: () -> Unit,
    val onSignIn: () -> Unit,
    val onLink: (String) -> Unit = {},
    val onLinkEdited: () -> Unit = {},
    val onRetry: () -> Unit = {},
)

private enum class ModpackPhase { Loading, SignIn, Updating, Ready }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModpackScreen(state: ModpackPageState, onBack: () -> Unit, snackbar: SnackbarHostState, actions: ModpackPageActions) {
    var linkOpen by rememberSaveable { mutableStateOf(false) }
    val launchCard = LocalLaunchCardHeight.current
    val fabPad = if (state.canUpdate && !state.loading && !state.needsSignIn && state.updating == null) Scale.FabSnackbarOffset else 0.dp
    PageScaffold(
        title = stringResource(R.string.modpack_title),
        subtitle = state.instance?.name,
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = launchCard + fabPad)) },
        actions = {
            val pack = state.pack
            if (!state.loading && state.updating == null && pack != null) Overflow(actions.onUpdateFromFile, { linkOpen = true }, actions.onBringBack.takeIf { pack.hasLeftOut })
        },
    ) { padding ->
        val updating = state.updating
        val phase = when {
            state.loading -> ModpackPhase.Loading
            state.needsSignIn -> ModpackPhase.SignIn
            updating != null -> ModpackPhase.Updating
            else -> ModpackPhase.Ready
        }
        val swap = AppMotion.fadeThrough()
        AnimatedContent(phase, transitionSpec = { swap }, label = "modpackPhase", modifier = Modifier.fillMaxSize().padding(padding)) { p ->
            when (p) {
                ModpackPhase.Loading -> LoadingBox()
                ModpackPhase.SignIn -> SignInToDownload(actions.onSignIn)
                ModpackPhase.Updating -> Box(Modifier.fillMaxSize().padding(PageMargin), contentAlignment = Alignment.Center) {
                    val u = state.updating
                    if (u != null) {
                        TaskProgress(
                            title = stringResource(R.string.modpack_updating),
                            step = u.stepText(),
                            progress = u.fraction(),
                            onCancel = actions.onCancel,
                            modifier = Modifier.widthIn(max = Scale.NarrowPageMaxWidth),
                        )
                    }
                }
                ModpackPhase.Ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
                    contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Scale.FabClearance + launchCard),
                    verticalArrangement = Arrangement.spacedBy(SegmentGap),
                ) {
                    val pack = state.pack
                    val instance = state.instance
                    val note = when {
                        pack?.projectId == null -> R.string.modpack_no_project
                        state.versionsFailed -> R.string.modpack_versions_failed
                        else -> null
                    }
                    val listed = state.versions.isNotEmpty() || state.otherVersions.isNotEmpty()
                    group(
                        "pack",
                        null,
                        listOfNotNull(
                            GroupRow("name") { seg -> SegmentedRow(seg, pack?.name ?: state.instance?.name.orEmpty(), body = pack?.takeIf { it.projectId != null }?.let { "Modrinth" }) },
                            GroupRow("current") { seg ->
                                SegmentedRow(seg, pack?.version ?: stringResource(R.string.modpack_unknown_version), body = stringResource(R.string.modpack_current))
                            },
                            if (note == null && listed && state.upToDate && instance != null) {
                                GroupRow("upToDate") { seg ->
                                    SegmentedRow(
                                        seg, stringResource(R.string.modpack_up_to_date),
                                        body = if (instance.loader == Loader.VANILLA) {
                                            stringResource(R.string.modpack_up_to_date_body_vanilla, instance.minecraftVersion)
                                        } else {
                                            stringResource(R.string.modpack_up_to_date_body, instance.minecraftVersion, loaderName(instance.loader))
                                        },
                                        leading = { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) },
                                    )
                                }
                            } else {
                                null
                            },
                        ),
                        first = true,
                    )
                    val picked = state.picked
                    if (pack?.projectId == null) {
                        item(key = "note") {
                            SegmentedRow(Seg.Single, stringResource(R.string.modpack_no_project), modifier = Modifier.padding(top = GroupGap))
                        }
                    } else if (state.versionsFailed) {
                        item(key = "note") {
                            NoticeCard(
                                Icons.Filled.Warning,
                                stringResource(R.string.modpack_versions_failed),
                                Modifier.padding(top = GroupGap),
                                tone = Tone.Error,
                            ) {
                                SecondaryButton(stringResource(R.string.try_again), actions.onRetry)
                            }
                        }
                    } else if (picked != null) {
                        group(
                            "changelog",
                            { stringResource(R.string.modpack_changelog) },
                            listOf(
                                GroupRow("changelog-${picked.id}") { seg ->
                                    SegmentedBox(seg) {
                                        Text(picked.versionNumber ?: picked.name, style = MaterialTheme.typography.titleMedium)
                                        changeWarnings(instance, picked).forEach { Warning(it, Modifier.padding(top = Space.xs)) }
                                        Text(
                                            picked.changelog?.trim()?.ifBlank { null } ?: stringResource(R.string.modpack_no_changelog),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 24,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = Space.xs),
                                        )
                                    }
                                },
                            ),
                        )
                    }
                    if (note == null) {
                        val row = { v: PackVersion ->
                            GroupRow(v.id) { seg -> VersionRow(seg, v, instance, installed = v.id == pack?.versionId, picked = v.id == picked?.id, onPick = actions.onPick) }
                        }
                        if (state.versions.isNotEmpty()) {
                            group("versions", { stringResource(R.string.modpack_versions) }, state.versions.map(row))
                        }
                        if (state.otherVersions.isNotEmpty()) {
                            group("other", { stringResource(R.string.modpack_other_versions) }, state.otherVersions.map(row))
                        }
                    }
                }
                AnimatedVisibility(
                    visible = state.canUpdate,
                    enter = AppMotion.popIn(),
                    exit = AppMotion.popOut(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = launchCard).padding(PageMargin),
                ) {
                    MainFab(
                        text = stringResource(R.string.modpack_update),
                        icon = Icons.Filled.Download,
                        onClick = actions.onAskUpdate,
                        iconLabel = stringResource(R.string.modpack_update),
                    )
                }
            }
            }
        }
    }
    state.confirm?.let { target -> ConfirmDialog(target, state.instance, actions.onConfirm, actions.onDismiss) }
    LaunchedEffect(state.confirm) { if (state.confirm != null) linkOpen = false }
    if (linkOpen && state.confirm == null) {
        LinkDialog(state.checkingLink, state.linkProblem, actions.onLink, actions.onLinkEdited) {
            linkOpen = false
            actions.onLinkEdited()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LinkDialog(checking: Boolean, problem: PackLinkProblem?, onLink: (String) -> Unit, onEdited: () -> Unit, onDismiss: () -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    val go = { if (link.isNotBlank() && !checking) onLink(link) }
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.modpack_update_from_link),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Text(stringResource(R.string.modpack_link_body), style = MaterialTheme.typography.bodyMedium)
                BrickField(
                    value = link,
                    onValueChange = { link = it; onEdited() },
                    label = stringResource(R.string.modpack_link_label),
                    singleLine = true,
                    isError = problem != null,
                    supportingText = when {
                        checking -> stringResource(R.string.modpack_link_checking)
                        problem != null -> stringResource(problem.text())
                        else -> null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.modpack_link_check), go, enabled = link.isNotBlank() && !checking) },
        dismissButton = { DialogButton(stringResource(R.string.modpack_cancel), onDismiss) },
    )
}

private fun PackLinkProblem.text(): Int = when (this) {
    PackLinkProblem.NOT_A_LINK -> R.string.import_link_not_a_link
    PackLinkProblem.NOT_HTTPS -> R.string.import_link_not_https
    PackLinkProblem.NOT_A_PACK -> R.string.modpack_link_not_a_pack
    PackLinkProblem.HOST_NOT_ALLOWED -> R.string.modpack_link_host
    PackLinkProblem.NO_VERSION -> R.string.modpack_link_no_version
    PackLinkProblem.OTHER_PACK -> R.string.modpack_link_other_pack
    PackLinkProblem.NOT_FOUND -> R.string.modpack_link_not_found
    PackLinkProblem.LOOKUP_FAILED -> R.string.modpack_link_lookup_failed
    PackLinkProblem.CURSEFORGE -> R.string.reason_error_curseforge_unsupported
}

/** What installing [v] changes about [instance] beyond the pack's own files. */
@Composable
private fun changeWarnings(instance: Instance?, v: PackVersion): List<String> =
    instance?.let { packChangeWarnings(it.minecraftVersion, it.loader, v.targetMinecraft(it), v.targetLoader(it)) }.orEmpty()

@Composable
private fun Warning(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = modifier)
}

@Composable
private fun VersionRow(seg: Seg, v: PackVersion, instance: Instance?, installed: Boolean, picked: Boolean, onPick: (PackVersion) -> Unit) {
    SegmentedPickRow(
        seg = seg,
        selected = picked,
        headline = { Text(v.versionNumber ?: v.name) },
        supporting = {
            Column {
                val mark = if (installed) stringResource(R.string.modpack_installed) else null
                Text(listOfNotNull(mark, v.type?.replaceFirstChar { it.uppercase() }, v.published?.take(10), v.gameVersions.lastOrNull()).joinToString(" · "))
                changeWarnings(instance, v).forEach { Warning(it) }
            }
        },
        onClick = { onPick(v) },
    )
}

@Composable
private fun Overflow(onUpdateFromFile: () -> Unit, onUpdateFromLink: () -> Unit, onBringBack: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(Icons.Filled.MoreVert, stringResource(R.string.export_more), { open = true })
        ExpressiveMenu(
            expanded = open,
            onDismissRequest = { open = false },
            entries = listOfNotNull(
                MenuEntry(stringResource(R.string.modpack_update_from_file)) { open = false; onUpdateFromFile() },
                MenuEntry(stringResource(R.string.modpack_update_from_link)) { open = false; onUpdateFromLink() },
                onBringBack?.let { MenuEntry(stringResource(R.string.modpack_bring_back)) { open = false; it() } },
            ),
        )
    }
}

@Composable
private fun ConfirmDialog(target: UpdateTarget, instance: Instance?, onUpdate: () -> Unit, onDismiss: () -> Unit) {
    val label = when (target) {
        is UpdateTarget.Version -> target.version.versionNumber ?: target.version.name
        is UpdateTarget.File -> target.name
        is UpdateTarget.Download -> target.name
    }
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.modpack_update_to, label),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                (target as? UpdateTarget.Version)?.let { changeWarnings(instance, it.version) }.orEmpty().forEach { Warning(it) }
                Text(stringResource(R.string.modpack_update_body), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.modpack_update), onUpdate) },
        dismissButton = { DialogButton(stringResource(R.string.modpack_cancel), onDismiss) },
    )
}

private const val MAX_NAMED = 5
