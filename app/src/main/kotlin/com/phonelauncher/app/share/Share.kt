package com.phonelauncher.app.share

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.phonelauncher.app.R
import com.phonelauncher.app.di.ShareDir
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

object Share {
    fun authority(context: Context) = "${context.packageName}.share"

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ShareEntryPoint {
        @ShareDir fun shareDir(): File
    }

    fun dir(context: Context): File =
        EntryPointAccessors.fromApplication(context.applicationContext, ShareEntryPoint::class.java).shareDir()

    /**
     * Opens the share sheet for [file]; logs leave the phone only through this. The file is copied
     * into [dir] first because the FileProvider serves nothing else. Returns false when it
     * could not be shared.
     */
    suspend fun file(context: Context, file: File, mimeType: String = "application/zip"): Boolean {
        val shared = withContext(Dispatchers.IO) {
            try {
                val dir = dir(context).apply { mkdirs() }
                if (file.canonicalFile.parentFile == dir.canonicalFile) file
                else file.copyTo(File(dir, file.name), overwrite = true)
            } catch (e: IOException) {
                null
            }
        } ?: return false
        return try {
            val uri = FileProvider.getUriForFile(context, authority(context), shared)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, shared.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, context.getString(R.string.share_title)).apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (e: IllegalArgumentException) {
            false
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    /** Opens the share sheet for a piece of text, such as a link. Returns false when no app can take it. */
    fun text(context: Context, text: String): Boolean = try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.share_title)).apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
