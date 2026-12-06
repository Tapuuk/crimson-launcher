package com.phonelauncher.app.ui.instance.version

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Biotech
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.EmptyState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.LoaderArt
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedPickRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.SignInToDownload
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.TaskProgressSheet
import com.phonelauncher.app.ui.create.MenuRow
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.app.ui.text.stepText
import com.phonelauncher.app.work.fraction
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersion

@Composable
fun VersionRoute(vm: VersionViewModel, onBack: () -> Unit, onSignIn: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.clearSignInError() else resumedBefore = true
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            snackbar.showSnackbar(
                when (e) {
                    is VersionEvent.Changed -> e.javaCleared?.let { res.getString(R.string.version_changed_java_cleared, it) } ?: res.getString(R.string.version_changed)
                    VersionEvent.Repaired -> res.getString(R.string.version_repaired)
                },
            )
        }
    }
    VersionScreen(
        state = state,
        snackbar = snackbar,
        actions = VersionActions(
            onBack = onBack,
            onSignIn = onSignIn,
            onVersion = vm::pickVersion,
            onSnapshots = vm::setShowSnapshots,
            onExperiments = vm::setShowExperiments,
            onLoader = vm::pickLoader,
            onLoaderVersion = vm::pickLoaderVersion,
            onApply = vm::apply,
            onReset = vm::reset,
            onDownloadAll = vm::downloadAll,
            onCancel = vm::cancel,
            onRetryLoader = vm::retryLoaderVersions,
        ),
    )
}

class VersionActions(
    val onBack: () -> Unit,
    val onSignIn: () -> Unit,
    val onVersion: (String) -> Unit,
    val onSnapshots: (Boolean) -> Unit,
    val onExperiments: (Boolean) -> Unit = {},
    val onLoader: (Loader) -> Unit,
    val onLoaderVersion: (String?) -> Unit,
    val onApply: () -> Unit,
    val onReset: () -> Unit,
    val onDownloadAll: () -> Unit,
    val onCancel: () -> Unit,
    val onRetryLoader: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VersionScreen(state: VersionUiState, snackbar: SnackbarHostState, actions: VersionActions) {
    val instance = state.instance
    PageScaffold(
        title = stringResource(R.string.version_title),
        subtitle = instance?.name,
        onBack = actions.onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
    ) { padding ->
        if (state.missing || instance == null) {
            if (state.missing) EmptyState(Icons.Filled.Warning, stringResource(R.string.instance_missing_title), stringResource(R.string.instance_missing_body), modifier = Modifier.padding(padding))
            return@PageScaffold
        }
        if (state.error == VersionError.SignIn) {
            SignInToDownload(actions.onSignIn, Modifier.padding(padding), state.offlineUnlocked)
            return@PageScaffold
        }
        var confirm by rememberSaveable { mutableStateOf(false) }
        val enabled = !state.installing
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = LocalLaunchCardHeight.current)
                .padding(horizontal = PageMargin, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(SegmentGap),
        ) {
            GroupHeader(stringResource(R.string.version_installed), first = true)
            SegmentedRow(
                seg = Seg.Single,
                headline = { Text(stringResource(R.string.version_minecraft, instance.minecraftVersion), style = MaterialTheme.typography.titleMediumEmphasized) },
                supporting = { Text(installedLoaderText(instance)) },
                leading = { LoaderArt(instance.loader, size = Scale.RowIcon) },
            )

            GroupHeader(stringResource(R.string.create_version))
            MenuRow(
                seg = Seg(0, 3),
                value = state.minecraftVersion.orEmpty(),
                label = stringResource(R.string.create_version),
                options = remember(state.versions) { state.versions.map { it to it } },
                selected = state.minecraftVersion.orEmpty(),
                onPick = actions.onVersion,
                enabled = enabled && state.versions.isNotEmpty(),
                leading = { LoaderArt(Loader.VANILLA, size = Scale.RowIcon) },
            )
            SegmentedSwitchRow(
                seg = Seg(1, 3),
                title = stringResource(R.string.create_show_snapshots),
                checked = state.showSnapshots,
                onCheckedChange = actions.onSnapshots,
                enabled = enabled,
                leading = { IconBadge(Icons.Filled.Science) },
            )
            SegmentedSwitchRow(
                seg = Seg(2, 3),
                title = stringResource(R.string.create_filter_experiments),
                checked = state.showExperiments,
                onCheckedChange = actions.onExperiments,
                enabled = enabled,
                leading = { IconBadge(Icons.Filled.Biotech) },
            )
            if (state.versionsFailed) ErrorLine(stringResource(R.string.create_versions_error))

            GroupHeader(stringResource(R.string.create_loader))
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                Loader.entries.forEachIndexed { i, loader ->
                    SegmentedPickRow(
                        seg = Seg(i, Loader.entries.size),
                        selected = state.loader == loader,
                        onClick = { actions.onLoader(loader) },
                        headline = { Text(loaderName(loader)) },
                        leading = { LoaderArt(loader, size = Scale.RowIcon) },
                        enabled = enabled,
                    )
                }
            }
            if (state.loader != Loader.VANILLA) {
                Spacer(Modifier.size(Space.s))
                if (state.loaderError) {
                    NoticeCard(
                        Icons.Filled.Warning,
                        stringResource(R.string.create_loader_error, loaderName(state.loader)),
                        tone = Tone.Error,
                        actions = { SecondaryButton(actions.onRetryLoader) { Text(stringResource(R.string.try_again)) } },
                    )
                } else if (state.loaderVersions.isEmpty()) {
                    if (!state.loadingVersions && !state.loadingLoaderVersions) ErrorLine(stringResource(R.string.version_no_loader_versions, loaderName(state.loader), state.minecraftVersion.orEmpty()))
                } else {
                    val auto = stringResource(R.string.auto_value, state.autoLoaderVersion.orEmpty())
                    MenuRow(
                        seg = Seg.Single,
                        value = state.loaderVersion ?: auto,
                        label = stringResource(R.string.create_loader_version, loaderName(state.loader)),
                        options = remember(state.loaderVersions, auto) { listOf<Pair<String?, String>>(null to auto) + state.loaderVersions.map { it to it } },
                        selected = state.loaderVersion,
                        onPick = actions.onLoaderVersion,
                        enabled = enabled,
                        showLabel = true,
                        leading = { LoaderArt(state.loader, size = Scale.RowIcon) },
                    )
                }
            }

            AnimatedVisibility(state.changed && !state.installing, enter = AppMotion.expandIn(), exit = AppMotion.collapseOut()) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(top = Space.l)) {
                    SecondaryButton(stringResource(R.string.version_reset), actions.onReset, Modifier.weight(1f))
                    MainButton(stringResource(R.string.version_apply), { confirm = true }, Modifier.weight(1f), enabled = state.canApply)
                }
            }

            GroupHeader(stringResource(R.string.version_download_all))
            SegmentedRow(
                seg = Seg.Single,
                headline = { Text(stringResource(R.string.version_download_all)) },
                supporting = { Text(stringResource(R.string.version_download_all_body)) },
                leading = { IconBadge(Icons.Filled.Download) },
                onClick = actions.onDownloadAll.takeIf { !state.installing },
            )
            if (state.installing) {
                val p = state.progress
                TaskProgressSheet(
                    title = stringResource(R.string.version_installing),
                    step = p?.stepText() ?: stringResource(R.string.version_checking),
                    progress = p?.fraction(),
                    onCancel = actions.onCancel,
                    onBack = actions.onBack,
                )
            }
            when (val e = state.error) {
                is VersionError.NoSpace -> ErrorLine(stringResource(R.string.install_no_space, formatBytes(e.needed), formatBytes(e.free)))
                VersionError.Failed -> ErrorLine(stringResource(R.string.version_failed))
                is VersionError.Busy -> ErrorLine(e.message)
                else -> Unit
            }
        }
        if (confirm) {
            ConfirmDialog(state, onConfirm = {
                confirm = false
                actions.onApply()
            }, onDismiss = { confirm = false })
        }
    }
}

@Composable
private fun installedLoaderText(instance: Instance): String = when {
    instance.loader == Loader.VANILLA -> stringResource(R.string.version_none)
    instance.loaderVersion != null -> "${loaderName(instance.loader)} ${instance.loaderVersion}"
    else -> loaderName(instance.loader)
}

@Composable
private fun loaderText(loader: Loader, version: String?): String =
    if (loader == Loader.VANILLA) stringResource(R.string.version_none) else listOfNotNull(loaderName(loader), version).joinToString(" ")

@Composable
private fun ErrorLine(text: String) {
    NoticeCard(
        icon = Icons.Filled.Warning,
        title = text,
        tone = Tone.Error,
        modifier = Modifier.padding(vertical = Space.s),
    )
}

internal fun isMinecraftDowngrade(from: String, to: String, versions: List<String>): Boolean {
    if (from == to) return false
    val fromParsed = MinecraftVersion.parseOrNull(from)
    val toParsed = MinecraftVersion.parseOrNull(to)
    if (fromParsed != null && toParsed != null) return toParsed < fromParsed
    val fromIdx = versions.indexOf(from)
    val toIdx = versions.indexOf(to)
    return fromIdx >= 0 && toIdx > fromIdx
}

@Composable
private fun ConfirmDialog(state: VersionUiState, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val instance = state.instance ?: return
    val target = state.target ?: return
    val mcChanged = target.minecraftVersion != instance.minecraftVersion
    val older = mcChanged && isMinecraftDowngrade(instance.minecraftVersion, target.minecraftVersion, state.versions)
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.version_confirm_title),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                if (mcChanged) Text(stringResource(R.string.version_confirm_minecraft, instance.minecraftVersion, target.minecraftVersion), style = MaterialTheme.typography.titleMedium)
                if (target.loader != instance.loader || target.loaderVersion != instance.loaderVersion) {
                    Text(
                        stringResource(R.string.version_confirm_loader, loaderText(instance.loader, instance.loaderVersion), loaderText(target.loader, target.loaderVersion)),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Text(
                    stringResource(if (target.loader == Loader.VANILLA && instance.loader != Loader.VANILLA) R.string.version_confirm_remove_loader else R.string.version_confirm_mods),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (older) Text(stringResource(R.string.version_confirm_downgrade), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.version_apply), onConfirm) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}
