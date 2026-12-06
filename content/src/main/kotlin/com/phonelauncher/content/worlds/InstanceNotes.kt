package com.phonelauncher.content.worlds

import java.io.File
import java.io.IOException

/** A plain text note per instance, kept in the instance folder like Prism keeps it in instance.cfg. */
class InstanceNotes(gameDir: File) {
    val file = File(gameDir, "notes.txt")

    fun read(): String = if (file.isFile) file.readText() else ""

    fun write(text: String) {
        if (text.isEmpty()) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".notes.txt.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Could not save notes")
        }
    }
}
