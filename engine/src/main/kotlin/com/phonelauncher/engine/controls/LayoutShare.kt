package com.phonelauncher.engine.controls

import android.app.Activity
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream

/** Layouts as .json files to send to another phone, in the same format the app saves them. */
object LayoutShare {
    const val MIME = "application/json"
    const val EXTENSION = ".crimson-controls.json"

    /** A file name for a layout called [name]; letters, digits, spaces, dashes and underscores survive. */
    fun fileName(name: String): String {
        val clean = name.map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ') it else ' ' }
            .joinToString("").trim().replace(Regex(" +"), " ").take(60).trim()
        return (clean.ifEmpty { "controls" }) + EXTENSION
    }

    /** The layout name a file called [fileName] stands for: the name without [EXTENSION] or another extension. */
    fun nameOf(fileName: String): String =
        if (fileName.endsWith(EXTENSION, ignoreCase = true)) fileName.dropLast(EXTENSION.length).trim()
        else fileName.substringBeforeLast('.').trim()

    /** The JSON a shared layout carries: shown, under the name it is shared as. */
    fun encode(layout: ControlLayout, name: String): String =
        ControlLayoutStore.json.encodeToString(ControlLayout.serializer(), layout.copy(version = ControlLayout.VERSION, hidden = false, name = name))

    /** Writes [layout] to [out], as [encode] makes it, and closes [out]. */
    fun writeTo(out: OutputStream, layout: ControlLayout, name: String) {
        out.use { it.write(encode(layout, name).toByteArray(Charsets.UTF_8)) }
    }

    /**
     * Writes [layout] as a file under [shareDir] for the share sheet, in a `layouts` folder that holds only the
     * newest shared layout, so older ones don't pile up.
     */
    fun write(shareDir: File, layout: ControlLayout, name: String): File {
        val dir = File(shareDir, "layouts")
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        return File(dir, fileName(name)).apply { writeText(encode(layout, name)) }
    }

    /** A picker that saves the layout called [name] wherever the player chooses, under [fileName]. */
    fun saveIntent(name: String): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(MIME)
        .putExtra(Intent.EXTRA_TITLE, fileName(name))

    /**
     * Writes [layout] to the app's share folder and opens the share sheet. The FileProvider serves only
     * `files/game/cache/share/` (app/src/main/res/xml/share_paths.xml).
     */
    fun send(activity: Activity, layout: ControlLayout, name: String, title: CharSequence): Boolean = runCatching {
        val file = write(File(activity.filesDir, "game/cache/share"), layout, name)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.share", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, title))
        true
    }.onFailure { Log.w("PlControls", "Could not share the layout", it) }.getOrDefault(false)
}
