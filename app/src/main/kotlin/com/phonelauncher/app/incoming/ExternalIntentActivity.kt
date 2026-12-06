package com.phonelauncher.app.incoming

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.MainActivity
import com.phonelauncher.app.R
import com.phonelauncher.app.auth.BrowserSignIn
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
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
            data.scheme == ContentResolver.SCHEME_CONTENT -> lifecycleScope.launch { receiveFile(data.toString(), intent.type) }
            else -> finish()
        }
    }

    private suspend fun receiveFile(uri: String, mimeType: String?) {
        val name = withContext(io) { runCatching { files.displayName(uri) }.getOrNull() }
        val mayBeModpack = IncomingKind.mayBeModpack(name, mimeType)
        if (!mayBeModpack) {
            Toast.makeText(this, R.string.incoming_not_supported, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val dir = paths.cacheDir.resolve("incoming").resolve(UUID.randomUUID().toString())
        val copied = try {
            files.copyInto(uri, dir, MODPACK_LIMIT)
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
            throw e
        } catch (e: Exception) {
            withContext(io) { dir.deleteRecursively() }
            null
        }
        val kind = copied?.let { file ->
            IncomingKind.of(
                withContext(io) { IncomingKind.looksLikeModpack(file) },
                IncomingKind.namedMrpack(name, mimeType),
                mayBeModpack,
            )
        }
        if (kind != IncomingKind.MODPACK) {
            copied?.let { withContext(io) { it.parentFile?.deleteRecursively() } }
            val message = if (kind == IncomingKind.DAMAGED_MODPACK) R.string.incoming_modpack_damaged else R.string.incoming_not_supported
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(ACTION_INCOMING_MODPACK)
                .putExtra(EXTRA_FILE, copied?.path)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        finish()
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
