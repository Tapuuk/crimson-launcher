package com.phonelauncher.content.worlds

import java.io.File
import java.io.IOException
import java.nio.file.Files

data class Screenshot(val file: File, val takenAtEpochMs: Long, val sizeBytes: Long)

class ScreenshotNameTakenException(val name: String) : IOException("A screenshot is already called $name")

/** The game's screenshots/ folder, newest first. */
class Screenshots(gameDir: File) {
    val dir = File(gameDir, "screenshots")

    fun list(): List<Screenshot> =
        dir.listFiles { f -> f.isFile && f.extension.lowercase() in IMAGE }.orEmpty()
            .map { Screenshot(it, it.lastModified(), it.length()) }
            .sortedWith(compareByDescending<Screenshot> { it.takenAtEpochMs }.thenByDescending { it.file.name })

    /** Deletes the given files when they are in [dir]; returns how many went. */
    fun delete(files: Collection<File>): Int {
        val root = dir.canonicalFile
        return files.count { f -> f.canonicalFile.parentFile == root && f.delete() }
    }

    /**
     * Renames a screenshot in [dir], keeping its extension, like Prism's Rename. Characters a file name can't hold
     * become `_`. Returns the renamed file.
     */
    fun rename(file: File, newName: String): File {
        if (file.parentFile?.canonicalFile != dir.canonicalFile || Files.isSymbolicLink(file.toPath()) || !file.isFile) {
            throw IOException("Not a screenshot: ${file.name}")
        }
        val base = newName.trim().removeSuffix(".${file.extension}").replace(ILLEGAL, "_").trim().trimStart('.').take(MAX_NAME)
        if (base.isEmpty()) throw IllegalArgumentException("Empty name")
        val target = File(dir, "$base.${file.extension}")
        if (target.name == file.name) return file
        // A rename that only changes case is the same file on a case-insensitive disk.
        if (target.exists() && !target.name.equals(file.name, ignoreCase = true)) throw ScreenshotNameTakenException(target.name)
        if (!file.renameTo(target)) throw IOException("Could not rename ${file.name}")
        return target
    }

    private companion object {
        val IMAGE = setOf("png", "jpg", "jpeg")
        val ILLEGAL = Regex("""[/\\:*?"<>|\u0000-\u001f]""")
        const val MAX_NAME = 120
    }
}
