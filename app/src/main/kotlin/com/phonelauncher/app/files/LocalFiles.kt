package com.phonelauncher.app.files

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.phonelauncher.core.model.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Files the user picks with the system file picker; game data lives in internal storage, so they are copied in. */
interface LocalFiles {
    fun displayName(uri: String): String

    /** Copies the picked document into [dir], keeping its name; throws [TooLargeException] past [maxBytes]. */
    suspend fun copyInto(uri: String, dir: File, maxBytes: Long = Long.MAX_VALUE): File

    /** Writes a document the user created with the system file picker, outside the app's storage; removes it if the write fails. */
    suspend fun writeTo(uri: String, write: (OutputStream) -> Unit)
}

class TooLargeException(maxBytes: Long) : IOException("File is larger than $maxBytes bytes")

@Singleton
class AndroidLocalFiles @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : LocalFiles {
    override fun displayName(uri: String): String {
        val u = Uri.parse(uri)
        context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return u.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = withContext(io) {
        val u = Uri.parse(uri)
        try {
            (context.contentResolver.openOutputStream(u, "wt") ?: error("Can't open $uri")).use(write)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) }
            throw e
        }
    }

    override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File = withContext(io) {
        val u = Uri.parse(uri)
        reportedSize(u)?.let { if (it > maxBytes) throw TooLargeException(maxBytes) }
        dir.mkdirs()
        val target = safeTarget(dir, displayName(uri))
        replaceWith(target, maxBytes) { context.contentResolver.openInputStream(u) ?: error("Can't open $uri") }
        target
    }

    private fun reportedSize(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()
}

/** Writes [open]'s bytes beside [target] and moves them over it only once they are all there, so a failed copy leaves an older file of that name as it was. */
internal fun replaceWith(target: File, maxBytes: Long, open: () -> InputStream) {
    val part = File(target.parentFile, ".${target.name}.part")
    try {
        open().use { input -> part.outputStream().use { copyCapped(input, it, maxBytes) } }
        java.nio.file.Files.move(part.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } catch (e: Exception) {
        part.delete()
        throw e
    }
}

/** Copies [input] to [output]; throws [TooLargeException] as soon as more than [maxBytes] arrive. */
internal fun copyCapped(input: InputStream, output: OutputStream, maxBytes: Long): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return total
        total += n
        if (total > maxBytes) throw TooLargeException(maxBytes)
        output.write(buffer, 0, n)
    }
}

/**
 * Picks where a picked file named [name] lands inside [dir]. The name comes from another app, so
 * separators, NUL and "."/".." are refused and the result must stay inside [dir].
 */
internal fun safeTarget(dir: File, name: String): File {
    val clean = name.replace(Regex("[/\\\\]"), "_")
    require(clean.isNotBlank() && clean != "." && clean != ".." && '\u0000' !in clean) { "Bad file name" }
    val root = dir.canonicalFile
    val target = File(root, clean).canonicalFile
    require(target.parentFile == root) { "Bad file name" }
    return target
}
