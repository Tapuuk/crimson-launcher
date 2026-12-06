package com.phonelauncher.app.ui.instance

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.ui.theme.LauncherColors
import com.phonelauncher.app.R
import com.phonelauncher.app.files.GameFilesProvider
import com.phonelauncher.app.instance.CopyParts
import com.phonelauncher.app.instance.InstanceOps
import com.phonelauncher.app.instance.InstanceShortcuts
import com.phonelauncher.app.instance.OpsEvent
import com.phonelauncher.app.instance.PendingDelete
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.BrickField
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.LauncherSwitch
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.instance.pages.ConfirmDialog
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import com.phonelauncher.app.ui.components.focusRing

sealed interface OpsDialog {
    data class Rename(val instance: Instance) : OpsDialog
    data class Copy(val instance: Instance) : OpsDialog
    data class Delete(val instance: Instance) : OpsDialog
}

@HiltViewModel
class InstanceOpsViewModel @Inject constructor(
    private val ops: InstanceOps,
    private val instances: InstanceRepository,
    private val icons: InstanceIconStore,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    val pending: StateFlow<List<PendingDelete>> = ops.pending

    private val _dialog = MutableStateFlow<OpsDialog?>(null)
    val dialog: StateFlow<OpsDialog?> = _dialog.asStateFlow()

    private val local = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    /** String resources for the Snackbar. */
    val messages: Flow<Int> = merge(
        ops.events.map { e ->
            when (e) {
                OpsEvent.Busy -> R.string.instance_busy
                OpsEvent.NoSpace -> R.string.instance_copy_no_space
                OpsEvent.Failed -> R.string.instance_change_failed
            }
        },
        local,
    )

    fun rename(id: String) = open(id, OpsDialog::Rename)

    fun copy(id: String) = open(id, OpsDialog::Copy)

    private val _hidden = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Ids of instances hidden by a confirmed delete, so a page showing one can close. */
    val hidden: Flow<String> = _hidden

    /** Asks first; the Undo Snackbar still follows a confirmed delete. */
    fun delete(id: String) = open(id, OpsDialog::Delete)

    private fun open(id: String, dialog: (Instance) -> OpsDialog) {
        viewModelScope.launch {
            val instance = instances.get(id) ?: return@launch
            if (ops.free(id)) _dialog.value = dialog(instance)
        }
    }

    fun dismiss() {
        _dialog.value = null
    }

    fun confirmRename(id: String, name: String) {
        dismiss()
        ops.inBackground { rename(id, name) }
    }

    fun confirmCopy(id: String, name: String, parts: CopyParts) {
        dismiss()
        ops.inBackground { copy(id, name, parts) }
    }

    /** Hides the instance for the Undo Snackbar; [hidden] gets its id only when it was hidden. */
    fun confirmDelete(id: String) {
        dismiss()
        viewModelScope.launch { if (ops.requestDelete(id)) _hidden.emit(id) }
    }

    fun undoDelete(id: String) = ops.undoDelete(id)

    fun commitDelete(id: String) = ops.commitDelete(id)

    fun createShortcut(id: String) {
        viewModelScope.launch {
            val instance = instances.get(id) ?: return@launch
            val pinned = withContext(io) { InstanceShortcuts.requestPin(context, instance, icons) }
            if (!pinned) local.tryEmit(R.string.instance_shortcut_unsupported)
        }
    }

    fun noFilesApp() {
        local.tryEmit(R.string.instance_no_files_app)
    }
}

/** Rename, Copy, Delete, Open folder and Create shortcut, for the Home menu and the instance overflow. */
class InstanceOpsHooks(
    val rename: (String) -> Unit,
    val copy: (String) -> Unit,
    val delete: (String) -> Unit,
    val openFolder: (String) -> Unit,
    val createShortcut: (String) -> Unit,
    val messages: Flow<String>,
    val hidden: Flow<String>,
)

/** Home's hooks, so the instance pane beside it shares Home's dialogs and Snackbar. */
val LocalInstanceOps = staticCompositionLocalOf<InstanceOpsHooks?> { null }

/** The hooks, plus their dialogs while one is open. The caller shows [InstanceOpsHooks.messages] in its Snackbar. */
@Composable
fun rememberInstanceOps(vm: InstanceOpsViewModel): InstanceOpsHooks {
    val context = LocalContext.current
    val res = LocalResources.current
    val dialog by vm.dialog.collectAsStateWithLifecycle()
    when (val d = dialog) {
        is OpsDialog.Rename -> RenameDialog(d.instance.name, onRename = { vm.confirmRename(d.instance.id, it) }, onDismiss = vm::dismiss)
        is OpsDialog.Copy -> CopyDialog(
            stringResource(R.string.instance_copy_name, d.instance.name),
            onCopy = { name, parts -> vm.confirmCopy(d.instance.id, name, parts) },
            onDismiss = vm::dismiss,
        )
        is OpsDialog.Delete -> ConfirmDialog(
            title = stringResource(R.string.instance_delete_title, d.instance.name),
            body = stringResource(R.string.instance_delete_body),
            confirm = stringResource(R.string.instance_delete),
            onConfirm = { vm.confirmDelete(d.instance.id) },
            onDismiss = vm::dismiss,
        )
        null -> Unit
    }
    return remember(vm, context, res) {
        InstanceOpsHooks(
            rename = vm::rename,
            copy = vm::copy,
            delete = vm::delete,
            openFolder = { id -> if (!openFolder(context, id)) vm.noFilesApp() },
            createShortcut = vm::createShortcut,
            messages = vm.messages.map(res::getString),
            hidden = vm.hidden,
        )
    }
}

private fun openFolder(context: Context, instanceId: String): Boolean {
    val uri = DocumentsContract.buildDocumentUri(GameFilesProvider.authority(context), instanceId)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

@Composable
private fun RenameDialog(current: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val valid = name.text.isNotBlank() && name.text.trim() != current
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.instance_rename_title),
        text = {
            BrickField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.instance_name),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { DialogButton(stringResource(R.string.instance_rename), { onRename(name.text) }, enabled = valid) },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CopyDialog(suggested: String, onCopy: (String, CopyParts) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(suggested) }
    val labels = listOf(
        R.string.instance_copy_worlds,
        R.string.instance_copy_options,
        R.string.instance_copy_resource_packs,
        R.string.instance_copy_shader_packs,
        R.string.instance_copy_screenshots,
        R.string.instance_copy_servers,
        R.string.instance_copy_mods,
    )
    val on = rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) { List(labels.size) { true }.toMutableStateList() }
    BrickDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.instance_copy_title),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                BrickField(
                    value = name,
                    onValueChange = { name = it },
                    label = stringResource(R.string.instance_name),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.instance_copy_include),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = LauncherColors.accentText,
                    modifier = Modifier.padding(top = Space.m, bottom = Space.xs),
                )
                labels.forEachIndexed { i, label ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Scale.TouchTarget)
                            .focusRing(MaterialTheme.shapes.small)
                            .toggleable(value = on[i], role = Role.Switch, onValueChange = { on[i] = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        LauncherSwitch(on[i], onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = {
            DialogButton(
                stringResource(R.string.instance_copy),
                { onCopy(name, CopyParts(on[0], on[1], on[2], on[3], on[4], on[5], on[6])) },
                enabled = name.isNotBlank(),
            )
        },
        dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
    )
}
