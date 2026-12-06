package com.phonelauncher.content.files

import com.phonelauncher.content.install.UnsafePathException
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Every name and path that comes from a server goes through here before it touches the disk. */
object SafePaths {
    private val ID = Regex("[A-Za-z0-9._+-]+")
    private val SHA1 = Regex("[0-9a-f]{40}")

    fun id(value: String, what: String): String {
        if (!ID.matches(value) || value == "." || value == "..") throw UnsafePathException(what, value)
        return value
    }

    fun sha1(value: String, what: String): String {
        if (!SHA1.matches(value)) throw UnsafePathException(what, value)
        return value
    }

    /** A relative path with `/` separators and no `..`, `\`, NUL or leading `/`. */
    fun relative(value: String, what: String): String {
        val bad = value.isBlank() || value.startsWith("/") || '\\' in value || '\u0000' in value ||
            value.split('/').any { it == ".." || it == "." || it.isEmpty() }
        if (bad) throw UnsafePathException(what, value)
        return value
    }

    fun resolve(base: File, relativePath: String, what: String): File {
        val file = File(base, relative(relativePath, what))
        val root = base.canonicalFile
        val canonical = file.canonicalFile
        if (!canonical.path.startsWith(root.path + File.separator)) throw UnsafePathException(what, relativePath)
        return file
    }
}

object AtomicFiles {
    /** [sync] flushes the bytes to disk before the rename, for files a crash must not leave empty. */
    fun write(target: File, bytes: ByteArray, sync: Boolean = false) {
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile(".atomic-", ".tmp", target.parentFile)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                if (sync) out.fd.sync()
            }
            replace(tmp, target)
        } finally {
            tmp.delete()
        }
    }

    fun write(target: File, text: String) = write(target, text.toByteArray())

    /** Copies [source] next to [target] first, so a reader never sees a half-written [target]. */
    fun copy(source: File, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile(".atomic-", ".tmp", target.parentFile)
        try {
            source.copyTo(tmp, overwrite = true)
            replace(tmp, target)
        } finally {
            tmp.delete()
        }
    }

    /** Moves [source] over [target] without deleting [target] first. */
    fun move(source: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            replace(source, target)
        } catch (_: AtomicMoveNotSupportedException) {
            copy(source, target)
            source.delete()
        }
    }

    private fun replace(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
