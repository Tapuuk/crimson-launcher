package com.phonelauncher.app.ui.modpack

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.NewerBuild
import com.phonelauncher.app.domain.OffStep
import com.phonelauncher.app.domain.WontStart
import com.phonelauncher.app.ui.components.BottomActionBar
import com.phonelauncher.app.ui.components.BrickCard
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.GroupGap
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.InstallErrorState
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedCheckRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.SignInToDownload
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.TaskProgress
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.VerdictBadge
import com.phonelauncher.app.ui.components.confirmLeave
import com.phonelauncher.app.ui.logs.LauncherLogViewModel
import com.phonelauncher.app.ui.logs.LogEventEffect
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.app.ui.text.graphicsModeName
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.memoryWarningText
import com.phonelauncher.app.ui.text.stepText
import com.phonelauncher.app.ui.text.text
import com.phonelauncher.app.work.FailureText
import com.phonelauncher.app.work.fraction
import com.phonelauncher.content.versions.LoaderVersionOrder
import com.phonelauncher.app.ui.content.ProblemSection
import com.phonelauncher.app.ui.content.ProblemSectionHeader
import com.phonelauncher.app.ui.content.byProblem
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.isControllerMod
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.app.ui.components.focusRing

class ModpackActions(
    val onBack: () -> Unit,
    val onPick: () -> Unit,
    val onSkipBroken: (Boolean) -> Unit,
    val onToggle: (String) -> Unit,
    val onSwitchMode: (Boolean) -> Unit,
    val onInstall: () -> Unit,
    val onCancel: () -> Unit,
    val onReset: () -> Unit,
    val onDone: () -> Unit,
    val onSignIn: () -> Unit = {},
    val onLink: (String) -> Unit = {},
    val onUpdateExisting: (String) -> Unit = {},
    val onReviewNew: () -> Unit = {},
    val onBrowserDownloads: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onShowLog: () -> Unit = {},
    val onCopyLog: () -> Unit = {},
)

@Composable
fun ModpackImportRoute(
    vm: ModpackImportViewModel,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onSignIn: () -> Unit = {},
    onUpdating: (String) -> Unit = {},
    onShowLog: () -> Unit = {},
    log: LauncherLogViewModel? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    if (log != null) LogEventEffect(log.events, snackbar)
    val updating = (state.stage as? PackStage.Updating)?.instanceId
    LaunchedEffect(updating) { updating?.let(onUpdating) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> vm.picked(uri?.toString()) }
    val downloading = state.stage is PackStage.Downloading
    val busyChecking = state.stage is PackStage.Checking || state.stage == PackStage.Copying || downloading
    val leave = confirmLeave(
        busy = busyChecking,
        title = if (downloading) R.string.leave_modpack_download_title else R.string.leave_install_title,
        body = if (downloading) R.string.leave_modpack_download_body else R.string.leave_install_body,
        keep = if (downloading) R.string.leave_modpack_download_keep else R.string.leave_install_keep,
    ) {
        vm.cancel()
        onBack()
    }
    // Leaving while the pack file moves to the update could stop between the move and starting the update.
    BackHandler(enabled = state.stage is PackStage.StartingUpdate) {}
    val back = { if (state.stage !is PackStage.StartingUpdate) leave() }
    val run by vm.browser.run.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        ModpackImportScreen(
            state,
            ModpackActions(
                onBack = back,
                onPick = { picker.launch(arrayOf("application/x-modrinth-modpack+zip", "application/zip", "application/octet-stream")) },
                onSkipBroken = vm::setSkipBroken,
                onToggle = vm::toggleEntry,
                onSwitchMode = vm::setSwitchMode,
                onInstall = vm::install,
                onCancel = vm::cancel,
                onReset = vm::reset,
                onDone = onDone,
                onSignIn = onSignIn,
                onLink = vm::fromUrl,
                onUpdateExisting = vm::updateExisting,
                onReviewNew = vm::reviewNew,
                onBrowserDownloads = vm::getAllFromBrowser,
                onRetry = vm::retryInstall,
                onShowLog = onShowLog,
                onCopyLog = { log?.copy() },
            ),
            snackbar = snackbar,
        )
        run?.let { BrowserDownloadScreen(it, vm.browser) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModpackImportScreen(state: ModpackUiState, actions: ModpackActions, snackbar: SnackbarHostState = remember { SnackbarHostState() }) {
    val plan = state.plan
    PageScaffold(
        title = plan?.name ?: stringResource(R.string.import_title),
        subtitle = plan?.let { p -> stringResource(R.string.pack_for, loaderName(p.loader), p.minecraftVersion) + (p.version?.let { " · $it" } ?: "") },
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
        bottomBar = {
            if (state.stage == PackStage.Review && plan != null) {
                BottomActionBar {
                    MainButton(
                        if (state.needsSignIn) stringResource(R.string.download_signin_title)
                        else if (plan.entries.isEmpty()) stringResource(R.string.import_install)
                        else pluralStringResource(R.plurals.pack_install_n, state.installCount, state.installCount),
                        if (state.needsSignIn) actions.onSignIn else actions.onInstall,
                        Modifier.fillMaxWidth(),
                        enabled = state.needsSignIn || state.installCount > 0 || plan.entries.isEmpty(),
                    )
                }
            }
        },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        AnimatedContent(
            targetState = state.stage,
            contentKey = { it::class },
            transitionSpec = { swap },
            modifier = Modifier.fillMaxSize().padding(padding),
            label = "packStage",
        ) { stage ->
            when (stage) {
                PackStage.Pick -> if (state.needsSignIn) SignInToDownload(actions.onSignIn, offlineUnlocked = state.offlineUnlocked) else PickPack(actions.onPick, actions.onLink)
                PackStage.Copying -> LoadingBox(label = stringResource(R.string.pack_copying))
                is PackStage.Downloading -> Box(Modifier.fillMaxSize().padding(PageMargin), contentAlignment = Alignment.Center) {
                    TaskProgress(
                        title = stringResource(R.string.import_link_downloading),
                        step = stage.total?.let { stringResource(R.string.import_link_bytes, formatBytes(stage.done), formatBytes(it)) } ?: formatBytes(stage.done),
                        progress = stage.total?.takeIf { it > 0 }?.let { stage.done / it.toFloat() },
                        onCancel = actions.onCancel,
                        modifier = Modifier.widthIn(max = Scale.NarrowPageMaxWidth),
                    )
                }
                is PackStage.Checking -> Box(Modifier.fillMaxSize().padding(PageMargin), contentAlignment = Alignment.Center) {
                    TaskProgress(
                        title = stringResource(R.string.pack_checking),
                        step = stringResource(R.string.pack_checking_step, stage.done, stage.total),
                        progress = if (stage.total > 0) stage.done / stage.total.toFloat() else null,
                        onCancel = actions.onCancel,
                        modifier = Modifier.widthIn(max = Scale.NarrowPageMaxWidth),
                    )
                }
                PackStage.Review -> Review(state, actions)
                PackStage.Choosing -> Box(Modifier.fillMaxSize())
                is PackStage.StartingUpdate, is PackStage.Updating -> LoadingBox()
                is PackStage.Installing -> Box(Modifier.fillMaxSize().padding(PageMargin), contentAlignment = Alignment.Center) {
                    val p = stage.progress
                    TaskProgress(
                        title = stringResource(R.string.pack_installing),
                        step = p?.stepText(),
                        progress = p?.fraction(),
                        onCancel = actions.onCancel,
                        modifier = Modifier.widthIn(max = Scale.NarrowPageMaxWidth),
                    )
                }
                is PackStage.Done -> EmptyState(
                    Icons.Filled.CheckCircle,
                    stringResource(R.string.pack_done_title),
                    withGone(stringResource(R.string.pack_done_body), stage),
                    actionLabel = stringResource(R.string.pack_done_button),
                    onAction = actions.onDone,
                    footer = state.browserFiles.takeIf { it.isNotEmpty() && stage.instanceId != null }?.let { files ->
                        {
                            BrickCard {
                                Text(stringResource(R.string.browser_dl_card_title, files.size), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.browser_dl_card_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SecondaryButton(stringResource(R.string.browser_dl_get_all), actions.onBrowserDownloads, Modifier.fillMaxWidth())
                            }
                        }
                    },
                )
                is PackStage.Failed -> {
                    val failure = stage.failure
                    val context = LocalContext.current
                    if (failure != null && stage.noSpace == null && stage.badLink == null) {
                        InstallErrorState(
                            cause = FailureText.cause(context, failure) ?: stage.message ?: stringResource(R.string.pack_failed),
                            details = listOfNotNull(
                                FailureText.step(context, failure),
                                FailureText.progress(context, failure),
                                stringResource(R.string.install_fail_resume).takeIf { failure.resumable },
                            ),
                            onRetry = if (failure.resumable) actions.onRetry else actions.onReset,
                            onShowLog = actions.onShowLog,
                            onCopyLog = actions.onCopyLog,
                        )
                    } else {
                        ErrorState(
                            stage.noSpace?.let { stringResource(R.string.install_no_space, formatBytes(it.first), formatBytes(it.second)) }
                                ?: stage.badLink?.let { stringResource(it.text()) }
                                ?: stage.message ?: stringResource(R.string.pack_failed),
                            actions.onReset,
                        )
                    }
                }
            }
        }
    }
    if (state.stage == PackStage.Choosing && plan != null) UpdateExistingDialog(state, plan, actions)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UpdateExistingDialog(state: ModpackUiState, plan: ModpackPlan, actions: ModpackActions) {
    BrickDialog(
        onDismissRequest = actions.onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = stringResource(R.string.pack_update_existing_title),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.pack_update_existing_body), style = MaterialTheme.typography.bodyMedium)
                choiceProblemText(state)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                    state.matches.forEachIndexed { i, m ->
                        val lines = matchLines(m, plan)
                        SegmentedRow(
                            seg = Seg(i, state.matches.size),
                            headline = { Text(stringResource(R.string.pack_update_instance, m.name)) },
                            supporting = if (lines.isNotEmpty()) {
                                {
                                    Column {
                                        lines.forEach { (line, warn) ->
                                            Text(line, style = MaterialTheme.typography.bodySmall, color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            } else null,
                            onClick = { actions.onUpdateExisting(m.instanceId) },
                        )
                    }
                }
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.pack_install_new), actions.onReviewNew) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), actions.onCancel) },
    )
}

@Composable
private fun choiceProblemText(state: ModpackUiState): String? = when (val p = state.choiceProblem) {
    null -> if (state.needsSignIn) stringResource(R.string.download_signin_title) else null
    is ChoiceProblem.Message -> p.text ?: stringResource(R.string.pack_update_not_started)
    is ChoiceProblem.AlreadyUpdating -> stringResource(R.string.pack_update_already, p.name)
    is ChoiceProblem.NoSpace -> stringResource(R.string.install_no_space, formatBytes(p.needed), formatBytes(p.free))
}

/** What updating [m] to [plan] does, each line with whether it is a warning. */
@Composable
private fun matchLines(m: PackMatch, plan: ModpackPlan): List<Pair<String, Boolean>> = buildList {
    val old = m.version
    val new = plan.version
    if (old != null && new != null) {
        val order = LoaderVersionOrder.compare(new, old)
        add(
            when {
                old == new -> stringResource(R.string.pack_update_reinstall, new) to false
                order < 0 -> stringResource(R.string.pack_update_downgrade, old, new) to true
                else -> stringResource(R.string.pack_update_versions, old, new) to false
            },
        )
    }
    packChangeWarnings(m.minecraftVersion, m.loader, plan.minecraftVersion, plan.loader).forEach { add(it to true) }
}

@Composable
private fun withGone(body: String, stage: PackStage.Done): String {
    var text = body
    if (stage.goneFiles > 0) {
        val names = stage.goneNames.joinToString(", ") + if (stage.goneFiles > stage.goneNames.size) ", …" else ""
        text += "\n\n" + pluralStringResource(R.plurals.pack_done_gone, stage.goneFiles, stage.goneFiles, names)
    }
    if (stage.unavailableFiles > 0) text += "\n\n" + unavailableText(stage.unavailableFiles, stage.unavailableNames)
    if (stage.newerBuilds.isNotEmpty()) text += "\n\n" + newerBuildsText(stage.newerBuilds)
    if (stage.wontStart.isNotEmpty()) text += "\n\n" + wontStartText(stage.wontStart)
    if (stage.offSteps.isNotEmpty()) text += "\n\n" + offStepsText(stage.offSteps, stage.offCount)
    return text
}

private fun LinkProblem.text(): Int = when (this) {
    LinkProblem.NOT_A_LINK -> R.string.import_link_not_a_link
    LinkProblem.NOT_HTTPS -> R.string.import_link_not_https
    LinkProblem.HOST_NOT_ALLOWED -> R.string.import_link_host
    LinkProblem.CURSEFORGE -> R.string.reason_error_curseforge_unsupported
    LinkProblem.DOWNLOAD_FAILED -> R.string.import_link_failed
    LinkProblem.TOO_LARGE -> R.string.import_link_too_large
}

/** Pick a file, or paste a link to one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PickPack(onPick: () -> Unit, onLink: (String) -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = PageMargin, end = PageMargin, top = Space.l, bottom = Space.l + LocalLaunchCardHeight.current)
                .widthIn(max = Scale.NarrowPageMaxWidth)
                .fillMaxWidth(),
        ) {
            MainButton(stringResource(R.string.pack_pick_button), onPick, Modifier.fillMaxWidth())
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack = maxWidth < 360.dp || fontScale >= 1.5f
                val field: @Composable (Modifier) -> Unit = { m ->
                    BrickField(
                        value = link,
                        onValueChange = { link = it },
                        label = stringResource(R.string.import_url),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank()) onLink(link) }),
                        modifier = m,
                    )
                }
                val button: @Composable (Modifier) -> Unit = { m ->
                    SecondaryButton(stringResource(R.string.import_title), { onLink(link) }, modifier = m, enabled = link.isNotBlank())
                }
                if (stack) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.fillMaxWidth()) {
                        field(Modifier.fillMaxWidth())
                        button(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        field(Modifier.weight(1f))
                        button(Modifier)
                    }
                }
            }
            Text(stringResource(R.string.import_formats), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val MAX_NAMED_UNAVAILABLE = 10
private const val MAX_NAMED_NEEDERS = 3

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Review(state: ModpackUiState, actions: ModpackActions) {
    val plan = state.plan ?: return
    val blocked = remember(plan) { plan.entries.filter { it.blocked } }
    val listed = remember(plan) { plan.entries.filterNot { it.blocked } }
    val cantDownload = plan.notAvailable.size + blocked.size
    val sections = remember(listed) { listed.byProblem({ it.verdict.isControllerMod }) { it.verdict.level }.toMap() }
    val broken = sections[ProblemSection.WONT_WORK].orEmpty()
    val risky = sections[ProblemSection.WARNINGS].orEmpty()
    val controllers = sections[ProblemSection.CONTROLLER].orEmpty()
    val optional = sections[ProblemSection.OTHER].orEmpty().filter { it.optional }
    var allOpen by rememberSaveable { mutableStateOf(false) }
    val mode = state.suggestedMode
    val choices = buildList<@Composable (Seg) -> Unit> {
        if (state.broken > 0) add { seg ->
            SegmentedSwitchRow(
                seg = seg,
                title = pluralStringResource(R.plurals.pack_remove_broken, state.broken, state.broken),
                body = stringResource(R.string.pack_remove_broken_body),
                checked = state.skipBroken,
                onCheckedChange = actions.onSkipBroken,
            )
        }
        if (mode != null && state.risky > 0) add { seg ->
            SegmentedSwitchRow(
                seg = seg,
                title = stringResource(R.string.pack_switch_mode, graphicsModeName(mode)),
                body = stringResource(R.string.pack_switch_mode_body),
                checked = state.switchMode,
                onCheckedChange = actions.onSwitchMode,
            )
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(SegmentGap),
            modifier = Modifier.weight(1f),
        ) {
            item(key = "summary") {
                if (plan.entries.isEmpty()) {
                    Text(stringResource(R.string.pack_no_mods), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Space.xs))
                } else if (broken.isEmpty() && risky.isEmpty() && controllers.isEmpty() && listed.isNotEmpty()) {
                    Text(stringResource(R.string.pack_no_phone_issues), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Space.xs))
                }
            }
            state.memory?.let { shortfall ->
                item(key = "memory") {
                    NoticeCard(Icons.Filled.Warning, memoryWarningText(shortfall), Modifier.padding(top = SegmentGap), tone = Tone.Error)
                }
            }
            if (choices.isNotEmpty()) {
                item(key = "choices-gap") { Spacer(Modifier.height(GroupGap)) }
                itemsIndexed(choices) { i, row -> row(Seg(i, choices.size)) }
            }
            if (cantDownload > 0) {
                item(key = "cant-download-header") {
                    GroupHeader(stringResource(R.string.pack_cant_download, cantDownload), first = choices.isEmpty() && state.memory == null)
                }
                itemsIndexed(plan.notAvailable, key = { i, n -> "off-$i-$n" }) { i, name ->
                    SegmentedRow(Seg(i, cantDownload), title = name, body = stringResource(R.string.pack_cant_not_on_modrinth))
                }
                itemsIndexed(blocked, key = { _, e -> "blocked-" + e.path }) { i, e ->
                    SegmentedRow(Seg(plan.notAvailable.size + i, cantDownload), title = e.meta.name, body = stringResource(R.string.pack_cant_author_blocks))
                }
            }
            if (broken.isNotEmpty() || risky.isNotEmpty()) {
                item(key = "issues-header") {
                    Box(with(AppMotion) { itemPlacement() }) {
                        GroupHeader(
                            stringResource(R.string.pack_phone_issues, broken.size + risky.size),
                            first = cantDownload == 0 && choices.isEmpty() && state.memory == null,
                        )
                    }
                }
                for ((key, label, rows) in listOf(
                    Triple("broken", R.string.pack_issue_broken, broken),
                    Triple("risky", R.string.pack_issue_risky, risky),
                )) {
                    if (rows.isEmpty()) continue
                    item(key = "issues-$key") {
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = Space.xs, bottom = Space.xs).then(with(AppMotion) { itemPlacement() }),
                        )
                    }
                    itemsIndexed(rows, key = { _, e -> e.path }) { i, e ->
                        Box(with(AppMotion) { itemPlacement() }) {
                            EntryRow(
                                e,
                                Seg(i, rows.size),
                                included = e.path !in state.skipSet,
                                onToggle = { actions.onToggle(e.path) },
                                locked = state.lockedOff(e),
                            )
                        }
                    }
                }
            }
            if (controllers.isNotEmpty()) {
                item(key = "controllers-header") {
                    Box(with(AppMotion) { itemPlacement() }) {
                        ProblemSectionHeader(ProblemSection.CONTROLLER, controllers.size, first = cantDownload == 0 && choices.isEmpty() && state.memory == null && broken.isEmpty() && risky.isEmpty())
                    }
                }
                itemsIndexed(controllers, key = { _, e -> e.path }) { i, e ->
                    Box(with(AppMotion) { itemPlacement() }) {
                        EntryRow(e, Seg(i, controllers.size), included = e.path !in state.skipSet, onToggle = { actions.onToggle(e.path) }, locked = false)
                    }
                }
            }
            if (optional.isNotEmpty()) {
                item(key = "optional-header") { GroupHeader(stringResource(R.string.pack_optional)) }
                item(key = "optional-body") {
                    Text(
                        stringResource(R.string.pack_optional_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Space.xs, end = Space.xs, bottom = Space.s),
                    )
                }
                itemsIndexed(optional, key = { _, e -> e.path }) { i, e ->
                    EntryRow(e, Seg(i, optional.size), included = e.path !in state.skipSet, onToggle = { actions.onToggle(e.path) }, locked = false)
                }
            }
            if (listed.isNotEmpty()) {
                item(key = "all-header") {
                    Box(with(AppMotion) { itemPlacement() }) {
                        AllModsHeader(stringResource(R.string.pack_all_mods, listed.size), allOpen) { allOpen = !allOpen }
                    }
                }
                if (allOpen) itemsIndexed(listed, key = { _, e -> "all-" + e.path }) { i, e ->
                    Box(with(AppMotion) { itemPlacement() }) {
                        EntryRow(
                            e,
                            Seg(i, listed.size),
                            included = e.path !in state.skipSet,
                            onToggle = { actions.onToggle(e.path) },
                            locked = state.lockedOff(e),
                        )
                    }
                }
            }
            if (plan.droppedJvmArgs.isNotEmpty()) item(key = "dropped-jvm-args") {
                Text(
                    stringResource(R.string.pack_dropped_jvm_args, plan.droppedJvmArgs.joinToString(" ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.l),
                )
            }
            if (plan.overrideFiles > 0) item(key = "overrides") {
                Text(
                    pluralStringResource(R.plurals.pack_overrides, plan.overrideFiles, plan.overrideFiles),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.l),
                )
            }
        }
    }
}

/** A section title that opens and closes the list under it. */
@Composable
private fun AllModsHeader(text: String, open: Boolean, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "allModsChevron")
    val stateDesc = stringResource(if (open) R.string.settings_phone_expanded else R.string.settings_phone_collapsed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Scale.TouchTarget)
            .semantics { stateDescription = stateDesc }
            .focusRing(MaterialTheme.shapes.small)
            .clickable(onClickLabel = text, onClick = onClick),
    ) {
        GroupHeader(text, Modifier.weight(1f))
        Icon(Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.rotate(turn))
    }
}

@Composable
private fun EntryRow(e: ModpackEntry, seg: Seg, included: Boolean, onToggle: () -> Unit, locked: Boolean) {
    SegmentedCheckRow(
        seg = seg,
        checked = included,
        onCheckedChange = { onToggle() },
        enabled = !locked,
        leading = e.verdict.level.takeIf { it == Level.RISKY || it == Level.BROKEN }?.let { level -> { VerdictBadge(level, compact = true) } },
        supporting = listOfNotNull(
            e.verdict.reasons.firstOrNull { it.level != Level.WORKS }?.text(),
            if (e.differentBuild) stringResource(R.string.pack_different_build) else null,
            if (e.addedFor.isNotEmpty()) stringResource(R.string.pack_added_missing, e.meta.name, e.addedFor.take(MAX_NAMED_NEEDERS).joinToString(", ")) else null,
        ).takeIf { it.isNotEmpty() }?.let { lines -> { Text(lines.joinToString(" · ")) } },
        headline = { Text(e.meta.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
private fun newerBuildsText(items: List<NewerBuild>): String {
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val listed = items.take(MAX_NAMED_UNAVAILABLE).joinToString("; ") { b ->
        res.getString(R.string.pack_newer_build_item, b.name, b.version, b.requiredBy.joinToString(", "))
    }
    return pluralStringResource(R.plurals.pack_newer_build, items.size, items.size, listed + if (items.size > MAX_NAMED_UNAVAILABLE) "; …" else "")
}

@Composable
private fun offStepsText(steps: List<OffStep>, total: Int): String {
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val lines = steps.map { s -> res.getString(if (s.missing) R.string.pack_off_missing else R.string.pack_off_needs, s.mod, s.needs) }
    val more = if (total > steps.size) listOf(res.getString(R.string.pack_off_more, total - steps.size)) else emptyList()
    return (lines + more + res.getString(R.string.pack_off_undo)).joinToString("\n")
}

@Composable
private fun wontStartText(items: List<WontStart>): String {
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    val listed = items.take(MAX_NAMED_UNAVAILABLE).joinToString("; ") { w ->
        val why = when (w.why) {
            WontStart.Why.BROWSER_DOWNLOAD -> res.getString(R.string.pack_wont_start_browser)
            WontStart.Why.NOT_ON_MODRINTH -> res.getString(R.string.pack_wont_start_missing)
            null -> ""
        }
        res.getString(R.string.pack_wont_start_item, w.mod, w.needs) + why
    }
    return pluralStringResource(R.plurals.pack_wont_start, items.size, items.size, listed + if (items.size > MAX_NAMED_UNAVAILABLE) "; …" else "")
}


@Composable
private fun unavailableText(count: Int, names: List<String>): String {
    val listed = names.joinToString(", ") + if (count > names.size) ", …" else ""
    return pluralStringResource(R.plurals.pack_unavailable, count, count, listed)
}
