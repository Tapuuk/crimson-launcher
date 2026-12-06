package com.phonelauncher.app.ui.export

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.Choice
import com.phonelauncher.app.ui.components.ConnectedChoice
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.content.export.InstanceExporter
import com.phonelauncher.content.export.ModListFormat
import com.phonelauncher.core.model.InstanceRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What "Export list" produced: the text and where it goes, or null text when it failed. */
data class ModListResult(val text: String?, val share: Boolean)

@HiltViewModel(assistedFactory = ExportListViewModel.Factory::class)
class ExportListViewModel @AssistedInject constructor(
    @Assisted val instanceId: String,
    private val instances: InstanceRepository,
    private val exporter: InstanceExporter,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String): ExportListViewModel
    }

    private val _results = Channel<ModListResult>(Channel.BUFFERED)
    val results: Flow<ModListResult> = _results.receiveAsFlow()

    fun export(format: ModListFormat, share: Boolean) {
        viewModelScope.launch {
            val text = try {
                instances.get(instanceId)?.let { exporter.modList(it, format) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _results.send(ModListResult(text, share))
        }
    }
}

/** Copies or shares what [ExportListViewModel] made; [onMessage] shows the Snackbar text. */
@Composable
fun ExportListEffects(vm: ExportListViewModel, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val res = LocalResources.current
    LaunchedEffect(vm) {
        vm.results.collect { r ->
            when {
                r.text == null -> onMessage(res.getString(R.string.export_failed))
                r.share -> if (!Share.text(context, r.text)) onMessage(res.getString(R.string.export_share_failed))
                else -> try {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(res.getString(R.string.export_list), r.text))
                    onMessage(res.getString(R.string.export_mod_list_copied))
                } catch (_: RuntimeException) {
                    onMessage(res.getString(R.string.export_failed))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExportListDialog(onExport: (ModListFormat, Boolean) -> Unit, onDismiss: () -> Unit) {
    var format by rememberSaveable { mutableStateOf(ModListFormat.MARKDOWN) }
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.export_list),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                ConnectedChoice(
                    options = listOf(
                        Choice(ModListFormat.MARKDOWN, stringResource(R.string.export_mod_list_markdown)),
                        Choice(ModListFormat.HTML, stringResource(R.string.export_mod_list_html)),
                        Choice(ModListFormat.TEXT, stringResource(R.string.export_mod_list_text)),
                        Choice(ModListFormat.JSON, stringResource(R.string.export_mod_list_json)),
                        Choice(ModListFormat.CSV, stringResource(R.string.export_mod_list_csv)),
                    ),
                    selected = format,
                    onSelect = { format = it },
                    vertical = true,
                )
            }
        },
        confirmButton = {
            DialogButton(stringResource(R.string.export_share), { onDismiss(); onExport(format, true) })
        },
        dismissButton = {
            DialogButton(stringResource(R.string.export_mod_list_copy), { onDismiss(); onExport(format, false) })
        },
    )
}
