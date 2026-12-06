package com.phonelauncher.app.ui.export

import android.net.Uri
import com.phonelauncher.app.ui.components.BottomActionBar
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Warning
import com.phonelauncher.app.ui.components.EmptyState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconPlace
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.SegmentedBox
import com.phonelauncher.app.ui.components.SegmentedCheckRow
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.SegmentedSwitchRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.confirmLeave
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.content.export.ExportFormat
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ExportRoute(vm: ExportViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val res = LocalResources.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var pendingNote by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberSaveExport(vm::saveTo)
    val leave = confirmLeave(
        busy = state.busy,
        title = R.string.leave_export_title,
        body = R.string.leave_export_body,
        keep = R.string.leave_export_keep,
    ) {
        vm.cancel()
        onBack()
    }
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                is ExportEvent.Ready -> {
                    val done = if (e.result.lookupFailed) res.getString(R.string.export_lookup_failed)
                    else if (vm.state.value.format == ExportFormat.PRISM) res.getString(R.string.export_done, e.file.name)
                    else res.getString(R.string.export_done_counts, e.file.name, e.result.referenced, e.result.bundled)
                    when (e.target) {
                        ExportEvent.Target.SAVE -> {
                            pendingNote = done
                            save(e.file)
                        }
                        ExportEvent.Target.SHARE -> {
                            val shared = Share.file(context, e.file, if (e.file.name.endsWith(".mrpack")) MRPACK_MIME else "application/zip")
                            scope.launch { snackbar.showSnackbar(if (shared) done else res.getString(R.string.export_share_failed)) }
                        }
                    }
                }
                ExportEvent.Saved -> {
                    val msg = pendingNote ?: res.getString(R.string.export_saved)
                    pendingNote = null
                    scope.launch { snackbar.showSnackbar(msg) }
                }
                ExportEvent.Failed -> {
                    pendingNote = null
                    scope.launch { snackbar.showSnackbar(res.getString(R.string.export_failed)) }
                }
            }
        }
    }
    ExportScreen(state, vm, snackbar, leave)
}

private const val MRPACK_MIME = "application/x-modrinth-modpack+zip"

/** Asks where to save an export, then hands the file and the picked place to [onSave]. */
@Composable
internal fun rememberSaveExport(onSave: (File, Uri) -> Unit): (File) -> Unit {
    // Saveable: the app can be killed while the picker is open, and the picked file would stay empty.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val onResult = { uri: Uri? ->
        val path = pending
        pending = null
        if (uri != null && path != null) onSave(File(path), uri)
    }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), onResult)
    val mrpack = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MRPACK_MIME), onResult)
    return { file ->
        pending = file.path
        if (file.name.endsWith(".mrpack")) mrpack.launch(file.name) else zip.launch(file.name)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExportScreen(state: ExportUiState, vm: ExportViewModel, snackbar: SnackbarHostState, onBack: () -> Unit) {
    PageScaffold(
        title = stringResource(R.string.export_title),
        subtitle = listOfNotNull(state.instance?.name, stringResource(state.format.label())).joinToString(" · "),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar, if (state.loading || state.instance == null) Modifier.padding(bottom = LocalLaunchCardHeight.current) else Modifier) },
        bottomBar = { if (!state.loading && state.instance != null) ExportBar(state, vm) },
    ) { padding ->
        if (state.loading) {
            LoadingBox(Modifier.padding(padding))
            return@PageScaffold
        }
        if (state.instance == null) {
            EmptyState(
                Icons.Filled.Warning,
                stringResource(R.string.instance_missing_title),
                stringResource(R.string.instance_missing_body),
                modifier = Modifier.padding(padding),
            )
            return@PageScaffold
        }
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize().imePadding(),
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
            ) {
                if (state.format != ExportFormat.PRISM) packGroup(state, vm, first = true)
                filesGroup(state, vm, first = state.format == ExportFormat.PRISM)
            }
        }
    }
}

private fun LazyListScope.packGroup(state: ExportUiState, vm: ExportViewModel, first: Boolean) {
    group(
        "pack",
        { stringResource(R.string.export_pack_details) },
        listOf(
            GroupRow("fields") { seg ->
                SegmentedBox(seg) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        Field(state.name, vm::setName, R.string.export_name)
                        Field(state.version, vm::setVersion, R.string.export_version)
                        if (state.format == ExportFormat.MODRINTH) Field(state.summary, vm::setSummary, R.string.export_summary, singleLine = false)
                    }
                }
            },
            GroupRow("optional") { seg ->
                SegmentedSwitchRow(
                    seg = seg,
                    title = stringResource(R.string.export_optional),
                    body = stringResource(R.string.export_optional_body),
                    checked = state.disabledOptional,
                    onCheckedChange = vm::setDisabledOptional,
                )
            },
        ),
        first = first,
    )
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: Int, singleLine: Boolean = true) {
    BrickField(
        value = value,
        onValueChange = onChange,
        label = stringResource(label),
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        modifier = Modifier.fillMaxWidth(),
        place = IconPlace.Segment,
    )
}

private fun LazyListScope.filesGroup(state: ExportUiState, vm: ExportViewModel, first: Boolean) {
    val rows = if (state.items.isEmpty()) {
        listOf(GroupRow("empty") { seg -> SegmentedRow(seg, stringResource(R.string.export_files_empty)) })
    } else {
        state.items.map { item ->
            GroupRow("item-${item.name}") { seg ->
                val checked = item.name in state.included
                SegmentedCheckRow(
                    seg = seg,
                    checked = checked,
                    onCheckedChange = { vm.toggle(item.name) },
                    headline = { Text(item.name) },
                    supporting = { Text(formatBytes(item.sizeBytes)) },
                    leading = { Icon(if (item.directory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                )
            }
        }
    }
    group("files", { stringResource(R.string.export_files) }, rows, first = first)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExportBar(state: ExportUiState, vm: ExportViewModel) {
    BottomActionBar {
        Column {
            if (state.busy) {
                Text(stringResource(R.string.export_working), style = MaterialTheme.typography.labelLarge)
                val progress = state.progress
                if (progress == null || progress.second <= 0) {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = Space.s))
                } else {
                    LinearWavyProgressIndicator(
                        progress = { (progress.first / progress.second.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = Space.s),
                    )
                }
            }
            val enabled = !state.busy && state.included.isNotEmpty()
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.fillMaxWidth()) {
                SecondaryButton(stringResource(R.string.export_share), { vm.export(ExportEvent.Target.SHARE) }, Modifier.weight(1f), enabled = enabled)
                MainButton(stringResource(R.string.export_save), { vm.export(ExportEvent.Target.SAVE) }, Modifier.weight(1f), enabled = enabled)
            }
        }
    }
}
