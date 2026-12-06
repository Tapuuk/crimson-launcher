package com.phonelauncher.app.ui.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.R
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.ui.components.BrickDialog
import com.phonelauncher.app.ui.components.DialogButton
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.net.LogUploadException
import com.phonelauncher.core.net.MclogsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** Prism's Upload log: the log, with [LogRedactor] applied, posted to mclo.gs. */
class LogUploader @Inject constructor(
    internal val export: LogExport,
    private val settings: SettingsRepository,
    private val mclogs: MclogsClient,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun keepsPlayerName(): Boolean = settings.settings.first().uploadKeepsPlayerName

    suspend fun confirmed(): Boolean = settings.settings.first().logUploadConfirmed

    suspend fun confirm() = settings.update { it.copy(logUploadConfirmed = true) }

    /** Returns the paste's link. */
    suspend fun upload(lines: List<String>): String {
        val redactor = LogRedactor(export.secrets(), BuildConfig.APPLICATION_ID, keepsPlayerName())
        val text = withContext(io) { lines.joinToString("\n") { redactor.redact(it) } }
        return mclogs.upload(text)
    }
}

sealed interface UploadUi {
    data object Idle : UploadUi
    data class Confirm(val keepsPlayerName: Boolean) : UploadUi
    data object Uploading : UploadUi
    data class Done(val url: String) : UploadUi
    /** [reason] is mclo.gs's own error text, when it gave one. */
    data class Failed(val reason: String?) : UploadUi
}

/** Upload log for one page: the one-time public warning, the upload, then the link or the error. */
class LogUploadFlow(private val scope: CoroutineScope, private val uploader: LogUploader, private val lines: suspend () -> List<String>) {
    private val _ui = MutableStateFlow<UploadUi>(UploadUi.Idle)
    val ui: StateFlow<UploadUi> = _ui.asStateFlow()
    private var busy = false

    fun start() {
        if (busy || _ui.value != UploadUi.Idle) return
        busy = true
        scope.launch {
            try {
                val confirmed = try {
                    uploader.confirmed()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _ui.value = UploadUi.Failed(null)
                    return@launch
                }
                if (confirmed) {
                    upload()
                } else {
                    val keeps = try {
                        uploader.keepsPlayerName()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    _ui.value = UploadUi.Confirm(keeps)
                }
            } finally {
                busy = false
            }
        }
    }

    fun confirm() {
        if (busy || _ui.value !is UploadUi.Confirm) return
        busy = true
        _ui.value = UploadUi.Uploading
        scope.launch {
            try {
                try {
                    uploader.confirm()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                upload()
            } finally {
                busy = false
            }
        }
    }

    fun retry() {
        if (busy || _ui.value !is UploadUi.Failed) return
        _ui.value = UploadUi.Idle
        start()
    }

    fun dismiss() {
        if (!busy && _ui.value != UploadUi.Uploading) _ui.value = UploadUi.Idle
    }

    private suspend fun upload() {
        _ui.value = UploadUi.Uploading
        _ui.value = try {
            UploadUi.Done(uploader.upload(lines()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: LogUploadException) {
            UploadUi.Failed(e.reason)
        } catch (_: Exception) {
            UploadUi.Failed(null)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LogUploadDialogs(ui: UploadUi, onConfirm: () -> Unit, onDismiss: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    when (ui) {
        UploadUi.Idle -> Unit
        is UploadUi.Confirm -> BrickDialog(
            onDismissRequest = onDismiss,
            icon = Icons.Filled.CloudUpload,
            title = stringResource(R.string.logs_upload_title),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text(stringResource(R.string.logs_upload_public, MclogsClient.STORAGE_DAYS))
                    Text(stringResource(if (ui.keepsPlayerName) R.string.logs_upload_redacted_keeps_name else R.string.logs_upload_redacted))
                }
            },
            confirmButton = { DialogButton(stringResource(R.string.logs_upload_confirm), onConfirm) },
            dismissButton = { DialogButton(stringResource(R.string.cancel), onDismiss) },
        )
        UploadUi.Uploading -> BrickDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = stringResource(R.string.logs_uploading),
            text = { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { LoadingIndicator(Modifier.size(Scale.TouchTarget)) } },
            confirmButton = {},
        )
        is UploadUi.Done -> BrickDialog(
            onDismissRequest = onDismiss,
            icon = Icons.Filled.CloudDone,
            title = stringResource(R.string.logs_uploaded_title),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text(stringResource(R.string.logs_uploaded_body, MclogsClient.STORAGE_DAYS))
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.medium) {
                        SelectionContainer {
                            Text(ui.url, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().padding(Space.l))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                        SecondaryButton(stringResource(R.string.logs_copy_link), { copyToClipboard(context, ui.url, sensitive = false) }, Modifier.weight(1f), icon = Icons.Filled.ContentCopy)
                        SecondaryButton(stringResource(R.string.share), { Share.text(context, ui.url) }, Modifier.weight(1f), icon = Icons.Filled.Share)
                    }
                }
            },
            confirmButton = { DialogButton(stringResource(R.string.done), onDismiss) },
        )
        is UploadUi.Failed -> BrickDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.logs_upload_failed_title),
            text = { Text(ui.reason?.let { stringResource(R.string.logs_upload_failed_reason, it) } ?: stringResource(R.string.logs_upload_failed_body)) },
            confirmButton = { DialogButton(stringResource(R.string.try_again), onRetry) },
            dismissButton = { DialogButton(stringResource(R.string.close), onDismiss) },
        )
    }
}
