package com.phonelauncher.app.incoming

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.MainActivity
import com.phonelauncher.app.R
import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.files.TooLargeException
import com.phonelauncher.app.ui.components.TaskProgressSheet
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * Receives what other apps send back: Microsoft's sign-in redirect, and a modpack the browser opens after a download or
 * another app shares. A modpack is copied in while this activity still holds the read grant, then goes to modpack import
 * and the launcher is brought forward without closing a running game.
 */
@AndroidEntryPoint
class ExternalIntentActivity : ComponentActivity() {
    @Inject lateinit var files: LocalFiles
    @Inject lateinit var paths: LauncherPaths
    @Inject lateinit var browserSignIn: BrowserSignIn
    @Inject @field:IoDispatcher lateinit var io: CoroutineDispatcher

    private var receiveJob: Job? = null
    private var copying by mutableStateOf(false)
    private var fileName by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        val data = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        when {
            data == null -> finish()
            data.scheme == AUTH_SCHEME && intent.action != Intent.ACTION_VIEW -> finish()
            data.scheme == AUTH_SCHEME -> {
                // Handed over in process: MainActivity is exported, so an intent extra could come from any app.
                browserSignIn.complete(data.toString())
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
                finish()
            }
            data.scheme == ContentResolver.SCHEME_CONTENT -> {
                setContent {
                    if (copying) {
                        LauncherTheme {
                            TaskProgressSheet(
                                title = fileName ?: stringResource(R.string.import_title),
                                step = stringResource(R.string.pack_copying),
                                progress = null,
                                onCancel = ::cancelReceive,
                            )
                        }
                    }
                }
                receiveJob = lifecycleScope.launch { receiveFile(data.toString(), intent.type) }
            }
            else -> finish()
        }
    }

    private fun cancelReceive() {
        receiveJob?.cancel()
        finish()
    }

    private suspend fun receiveFile(uri: String, mimeType: String?) {
        val name = withContext(io) { runCatching { files.displayName(uri) }.getOrNull() }
        val mayBeModpack = IncomingKind.mayBeModpack(name, mimeType)
        if (!mayBeModpack) {
            Toast.makeText(this, R.string.incoming_not_supported, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        fileName = name
        copying = true
        val dir = paths.cacheDir.resolve("incoming").resolve(UUID.randomUUID().toString())
        val copied = try {
            files.copyInto(uri, dir, MODPACK_LIMIT)
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            copying = false
            Toast.makeText(this, incomingErrorMessage(e), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val kind = try {
            IncomingKind.of(
                withContext(io) { IncomingKind.looksLikeModpack(copied) },
                IncomingKind.namedMrpack(name, mimeType),
                mayBeModpack,
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            throw e
        }
        if (kind != IncomingKind.MODPACK) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            val message = if (kind == IncomingKind.DAMAGED_MODPACK) R.string.incoming_modpack_damaged else R.string.incoming_not_supported
            copying = false
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // Android blocks activity starts from the background, so a copy that ends there waits for the user to come back.
        try {
            lifecycle.withStarted {
                copying = false
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .setAction(ACTION_INCOMING_MODPACK)
                        .putExtra(EXTRA_FILE, copied.path)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
                finish()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            throw e
        }
    }

    companion object {
        /** Modpacks with their overrides can be large; anything past this is refused while copying. */
        internal const val MODPACK_LIMIT = 2L * 1024 * 1024 * 1024

        const val AUTH_SCHEME = BuildConfig.AUTH_SCHEME
        const val ACTION_INCOMING_MODPACK = "com.phonelauncher.action.INCOMING_MODPACK"

        /** Path of the copied file, or absent when it could not be read. */
        const val EXTRA_FILE = "file"
    }
}

@StringRes
internal fun incomingErrorMessage(error: Throwable): Int = when (error) {
    is TooLargeException -> R.string.import_link_too_large
    else -> R.string.incoming_not_supported
}
