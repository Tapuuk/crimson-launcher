package com.phonelauncher.app.ui.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.Dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.ui.components.IconBadge
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.components.SegmentGap
import com.phonelauncher.app.ui.components.SegmentedRow
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.export.ExportListViewModel
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.mods.ModsActions
import com.phonelauncher.app.ui.instance.mods.ModsRoute
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.app.ui.instance.mods.warning
import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.app.ui.instance.packs.PacksRoute
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModSource
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class ContentPagesUi(val loading: Boolean = true, val counts: Map<ContentKind, Int> = emptyMap(), val warnings: Int = 0)

/** The page list for an instance's content: what each page holds, and which pages apply. */
@HiltViewModel(assistedFactory = ContentPagesViewModel.Factory::class)
class ContentPagesViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val paths: LauncherPaths,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ContentPagesViewModel
    }

    private val _state = MutableStateFlow(ContentPagesUi())
    val state: StateFlow<ContentPagesUi> = _state.asStateFlow()
    private var refreshJob: Job? = null
    private val refreshSeq = AtomicLong(0)

    fun refresh() {
        val seq = refreshSeq.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            try {
                val instance = instances.get(instanceId) ?: return@launch
                val game = paths.gameDir(instanceId)
                val result = withContext(io) {
                    coroutineScope {
                        val installedDeferred = async { mods.installed(instance) }
                        val resourceDeferred = async { packCount(File(game, ContentKind.RESOURCE_PACKS.folder)) }
                        val shaderDeferred = async { packCount(File(game, ContentKind.SHADER_PACKS.folder)) }
                        val dataDeferred = async { DataPackTargets.count(game) }
                        val installed = installedDeferred.await()
                        val counts = buildMap {
                            put(ContentKind.MODS, installed.size)
                            put(ContentKind.RESOURCE_PACKS, resourceDeferred.await())
                            put(ContentKind.SHADER_PACKS, shaderDeferred.await())
                            dataDeferred.await()?.let { put(ContentKind.DATA_PACKS, it) }
                        }
                        ContentPagesUi(
                            loading = false,
                            counts = counts,
                            warnings = installed.count { it.enabled && it.warning() != null },
                        )
                    }
                }
                if (refreshSeq.get() == seq) _state.value = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (refreshSeq.get() == seq) _state.value = _state.value.copy(loading = false)
            } finally {
                // Keep loading = true when a newer refresh replaced this one.
                if (refreshSeq.get() == seq && _state.value.loading) _state.value = _state.value.copy(loading = false)
            }
        }
    }

    private fun packCount(dir: File) = dir.listFiles().orEmpty().count { PackFiles.isPack(it) }
}

private val DEFAULT_KINDS = listOf(ContentKind.MODS, ContentKind.RESOURCE_PACKS, ContentKind.SHADER_PACKS)

/** The content group of the instance hub: one row per page with its count, and the warning banner. */
@Composable
fun ContentPagesGroup(instanceId: String, bottom: Dp, onOpen: (ContentKind, onlyWarnings: Boolean) -> Unit) {
    val vm = hiltViewModel<ContentPagesViewModel, ContentPagesViewModel.Factory>(key = "pages-$instanceId", creationCallback = { it.create(instanceId) })
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refresh() }
    var resumedBefore by remember { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        if (resumedBefore) vm.refresh() else resumedBefore = true
        onPauseOrDispose {}
    }
    val kinds = if (state.counts.isEmpty()) DEFAULT_KINDS else ContentKind.entries.filter { it in state.counts }
    LazyColumn(
        contentPadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xs, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(SegmentGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (state.warnings > 0) {
            item(key = "warnings") {
                SegmentedRow(
                    seg = Seg(0, 1),
                    headline = { Text(pluralStringResource(R.plurals.content_may_not_work, state.warnings, state.warnings)) },
                    leading = {
                        IconBadge(
                            Icons.Filled.Warning,
                            container = MaterialTheme.colorScheme.errorContainer,
                            content = MaterialTheme.colorScheme.onErrorContainer,
                            shape = MaterialTheme.shapes.medium,
                        )
                    },
                    onClick = { onOpen(ContentKind.MODS, true) },
                    modifier = Modifier.padding(bottom = Space.m),
                )
            }
        }
        kinds.forEachIndexed { i, kind ->
            item(key = kind.name) {
                SegmentedRow(
                    seg = Seg(i, kinds.size),
                    headline = { Text(kind.title()) },
                    leading = { IconBadge(kind.glyph(), shape = MaterialTheme.shapes.medium) },
                    trailing = {
                        Text(
                            state.counts[kind]?.toString().orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = { onOpen(kind, false) },
                )
            }
        }
    }
}

/** A content page, with its view models. */
@Composable
fun ContentDestination(
    instanceId: String,
    kind: ContentKind,
    onlyWarnings: Boolean,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onOpenMod: (String, ModSource) -> Unit,
) {
    if (kind == ContentKind.MODS) {
        val vm = hiltViewModel<ModsViewModel, ModsViewModel.Factory>(creationCallback = { it.create(instanceId) })
        val importVm = hiltViewModel<FileImportViewModel, FileImportViewModel.Factory>(key = "mods-import-$instanceId", creationCallback = { it.create(instanceId) })
        val listVm = hiltViewModel<ExportListViewModel, ExportListViewModel.Factory>(key = "mods-list-$instanceId", creationCallback = { it.create(instanceId) })
        var warningsApplied by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(vm, onlyWarnings) {
            if (onlyWarnings && !warningsApplied) {
                warningsApplied = true
                vm.setOnlyWarnings(true)
            }
        }
        ModsRoute(vm, importVm, ModsActions(onBack, onDownload, onOpenMod, vm.openableSources), listVm)
    } else {
        val vm = hiltViewModel<PacksViewModel, PacksViewModel.Factory>(creationCallback = { it.create(instanceId, kind) })
        PacksRoute(vm, onBack, onDownload = onDownload)
    }
}
