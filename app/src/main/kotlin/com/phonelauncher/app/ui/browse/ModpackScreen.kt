package com.phonelauncher.app.ui.browse

import com.phonelauncher.app.ui.components.RowButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.ErrorState
import com.phonelauncher.app.ui.components.GroupHeader
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.NoticeCard
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.ProjectIcon
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.TaskProgress
import com.phonelauncher.app.ui.components.Tone
import com.phonelauncher.app.ui.firstrun.openUrl
import com.phonelauncher.app.ui.components.confirmLeave
import com.phonelauncher.app.ui.text.formatBytes
import com.phonelauncher.app.ui.text.loaderName
import com.phonelauncher.core.model.ModMetadata

@Composable
fun ModpackRoute(vm: ModpackViewModel, onBack: () -> Unit, onReady: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.ready.collect(onReady) }
    ModpackScreen(state, onBack, onInstall = vm::install, onCancel = vm::cancel, onRetry = vm::load)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModpackScreen(state: ModpackUi, onBack: () -> Unit, onInstall: (String) -> Unit, onCancel: () -> Unit, onRetry: () -> Unit) {
    val project = state.project
    val leave = confirmLeave(
        busy = state.downloading != null,
        title = R.string.leave_modpack_download_title,
        body = R.string.leave_modpack_download_body,
        keep = R.string.leave_modpack_download_keep,
        onLeave = onBack,
    )
    PageScaffold(title = project?.title.orEmpty(), subtitle = project?.author, onBack = leave) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding))
            state.error || project == null -> ErrorState(stringResource(R.string.modpack_error), onRetry, Modifier.padding(padding))
            else -> LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.s, bottom = Space.xl + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                item(key = "about") {
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    var clipped by remember { mutableStateOf(false) }
                    val description = @Composable {
                        Text(
                            project.description,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (expanded) Int.MAX_VALUE else DESCRIPTION_LINES,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
                        )
                    }
                    SegmentedRow(
                        seg = Seg.Single,
                        headline = {
                            if (project.downloads > 0) {
                                Text(stringResource(R.string.browse_downloads, compactCount(project.downloads)), style = MaterialTheme.typography.labelLarge)
                            } else {
                                description()
                            }
                        },
                        supporting = if (project.downloads > 0) description else null,
                        leading = { ProjectIcon(project.iconUrl, Icons.Filled.Inventory2) },
                        onClick = if (clipped || expanded) {
                            { expanded = !expanded }
                        } else {
                            null
                        },
                    )
                }
                val downloading = state.versions.firstOrNull { it.versionId == state.downloading }
                if (downloading != null) {
                    item(key = "progress") {
                        TaskProgress(
                            title = stringResource(R.string.modpack_downloading, downloading.version ?: downloading.name),
                            step = state.totalBytes?.let { stringResource(R.string.import_link_bytes, formatBytes(state.doneBytes), formatBytes(it)) }
                                ?: formatBytes(state.doneBytes),
                            progress = state.totalBytes?.takeIf { it > 0 }?.let { state.doneBytes / it.toFloat() },
                            onCancel = onCancel,
                            modifier = Modifier.padding(top = Space.s),
                        )
                    }
                }
                if (state.tooLarge || state.noSpace != null || state.downloadFailed) {
                    item(key = "failed") {
                        val noSpace = state.noSpace
                        NoticeCard(
                            icon = Icons.Filled.Warning,
                            title = when {
                                state.tooLarge -> stringResource(R.string.import_link_too_large)
                                noSpace != null -> stringResource(R.string.install_no_space, formatBytes(noSpace.first), formatBytes(noSpace.second))
                                else -> stringResource(R.string.modpack_download_failed)
                            },
                            modifier = Modifier.padding(top = Space.s),
                            tone = Tone.Error,
                        )
                    }
                }
                item(key = "versions") { GroupHeader(stringResource(R.string.modpack_versions)) }
                itemsIndexed(state.versions, key = { i, v -> v.versionId ?: "v$i" }) { i, v ->
                    VersionRow(v, Seg(i, state.versions.size), enabled = state.downloading == null, onInstall = onInstall)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VersionRow(v: ModMetadata, seg: Seg, enabled: Boolean, onInstall: (String) -> Unit) {
    val id = v.versionId
    val canDownload = id != null && v.downloadUrl != null
    SegmentedRow(
        seg = seg,
        headline = { Text(v.version ?: v.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supporting = {
            Text(
                listOfNotNull(
                    v.gameVersions.firstOrNull(),
                    v.loaders.firstOrNull()?.let { loaderName(it) },
                    if (!canDownload) stringResource(R.string.modpack_browser_only) else null,
                ).joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailing = {
            val page = v.websiteUrl
            if (!canDownload && page != null) {
                val context = LocalContext.current
                RowButton(stringResource(R.string.modpack_open_page), { openUrl(context, page) })
            } else {
                RowButton(stringResource(R.string.modpack_install), { id?.let(onInstall) }, enabled = enabled && canDownload)
            }
        },
    )
}

private const val DESCRIPTION_LINES = 5
