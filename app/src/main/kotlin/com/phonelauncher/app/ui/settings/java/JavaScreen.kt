package com.phonelauncher.app.ui.settings.java

import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.GroupRow
import com.phonelauncher.app.ui.components.IconAction
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.IconPlace
import androidx.compose.runtime.saveable.rememberSaveable
import com.phonelauncher.app.ui.components.LoadingBox
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.group
import com.phonelauncher.app.ui.motion.AppMotion

@Composable
fun JavaRoute(vm: JavaViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = LocalResources.current
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            snackbar.showSnackbar(
                when (e) {
                    is JavaEvent.Removed -> res.getString(R.string.java_removed, e.major)
                    is JavaEvent.RemoveFailed -> res.getString(R.string.java_remove_failed, e.major)
                    JavaEvent.InUse -> res.getString(R.string.java_in_use)
                    is JavaEvent.DownloadFailed -> res.getString(R.string.java_download_failed, e.major)
                },
            )
        }
    }
    JavaScreen(state, snackbar, onBack, vm::remove, vm::download)
}

@Composable
private fun usedText(size: String, names: List<String>): String = when {
    names.isEmpty() -> stringResource(R.string.java_unused, size)
    names.size <= 2 -> stringResource(R.string.java_used_by, size, names.joinToString(", "))
    else -> stringResource(R.string.java_used_by, size, pluralStringResource(R.plurals.java_used_by_more, names.size - 2, names.take(2).joinToString(", "), names.size - 2))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun JavaScreen(state: JavaUiState, snackbar: SnackbarHostState, onBack: () -> Unit, onRemove: (Int) -> Unit, onDownload: (Int) -> Unit) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    var confirmingMajor by rememberSaveable { mutableStateOf<Int?>(null) }
    val confirming = confirmingMajor?.let { m -> state.installed.firstOrNull { it.major == m } }
    confirming?.let { j ->
        BrickDialog(
            onDismissRequest = { confirmingMajor = null },
            title = stringResource(R.string.java_remove_title, j.major),
            text = { Text(stringResource(R.string.java_remove_body, size(j.sizeBytes))) },
            confirmButton = {
                DialogButton(stringResource(R.string.java_remove_confirm), { confirmingMajor = null; onRemove(j.major) }, destructive = true)
            },
            dismissButton = { DialogButton(stringResource(R.string.cancel), { confirmingMajor = null }) },
        )
    }
    PageScaffold(
        title = stringResource(R.string.java_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = LocalLaunchCardHeight.current)) },
    ) { padding ->
        val swap = AppMotion.fadeThrough()
        AnimatedContent(
            targetState = state.loading,
            transitionSpec = { swap },
            label = "javaLoading",
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) { loading ->
            if (loading) {
                LoadingBox()
                return@AnimatedContent
            }
            LazyColumn(
                contentPadding = PaddingValues(start = PageMargin, end = PageMargin, bottom = Space.xl + LocalLaunchCardHeight.current),
                verticalArrangement = Arrangement.spacedBy(SegmentGap),
                modifier = Modifier.widthIn(max = Scale.PageMaxWidth).fillMaxSize(),
            ) {
                group(
                    "installed", { stringResource(R.string.java_installed) }, first = true,
                    rows = if (state.installed.isEmpty()) {
                        listOf(GroupRow("none") { seg -> SegmentedRow(seg, stringResource(R.string.java_none_installed)) })
                    } else {
                        state.installed.map { j ->
                            GroupRow("jre${j.major}") { seg ->
                                SegmentedRow(
                                    seg, stringResource(R.string.java_version, j.major),
                                    body = when {
                                        state.removing == j.major -> stringResource(R.string.java_removing)
                                        state.busy -> stringResource(R.string.java_waiting_for_download)
                                        else -> usedText(size(j.sizeBytes), j.usedBy)
                                    },
                                    leading = { IconBadge(Icons.Filled.Coffee) },
                                    trailing = {
                                        IconAction(
                                            Icons.Outlined.Delete,
                                            stringResource(R.string.java_remove, j.major),
                                            onClick = { confirmingMajor = j.major },
                                            place = IconPlace.Segment,
                                            enabled = !state.busy && state.removing == null,
                                        )
                                    },
                                )
                            }
                        }
                    },
                )
                if (state.downloads.isNotEmpty()) group(
                    "download", { stringResource(R.string.java_download) },
                    rows = state.downloads.map { d ->
                        GroupRow("dl${d.major}") { seg ->
                            val done = d.done
                            SegmentedRow(
                                seg = seg,
                                headline = { Text(stringResource(R.string.java_version, d.major)) },
                                supporting = {
                                    val swap = AppMotion.fadeThrough()
                                    AnimatedContent(done != null, transitionSpec = { swap }, label = "javaDownloadState") { downloading ->
                                        if (!downloading) {
                                            Text(size(d.sizeBytes))
                                        } else {
                                            val shown = done ?: 0L
                                            val total = d.total ?: d.sizeBytes
                                            val fraction by animateFloatAsState(
                                                if (total > 0) (shown.toFloat() / total).coerceIn(0f, 1f) else 0f,
                                                MaterialTheme.motionScheme.defaultEffectsSpec(),
                                                label = "javaDownloadFraction",
                                            )
                                            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                                                if (total > 0) {
                                                    Text(stringResource(R.string.java_progress, size(shown), size(total)))
                                                    LinearWavyProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                                                } else {
                                                    Text(size(shown))
                                                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                                }
                                            }
                                        }
                                    }
                                },
                                leading = {
                                    IconBadge(
                                        Icons.Filled.Coffee,
                                        container = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        content = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                trailing = {
                                    val swap = AppMotion.fadeThrough()
                                    AnimatedContent(done == null, transitionSpec = { swap }, label = "javaDownloadAction") { idle ->
                                        if (idle) {
                                            IconAction(
                                                Icons.Outlined.Download,
                                                stringResource(R.string.java_download_one, d.major),
                                                onClick = { onDownload(d.major) },
                                                place = IconPlace.Segment,
                                            )
                                        } else {
                                            LoadingIndicator(Modifier.size(Scale.RowIcon))
                                        }
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }
    }
}
