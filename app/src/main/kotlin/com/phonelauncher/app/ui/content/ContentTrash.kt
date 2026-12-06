package com.phonelauncher.app.ui.content

import java.io.File

/**
 * Removed files wait in [root] while the Undo Snackbar shows, then get purged. Whatever is left from an earlier
 * visit is purged when the page opens.
 */
class ContentTrash(private val root: File) {
    class Batch internal constructor(internal val dir: File, internal val moved: List<Pair<File, File>>) {
        val count: Int get() = moved.size
    }

    fun move(files: List<File>): Batch {
        val dir = File(root, System.nanoTime().toString()).apply { mkdirs() }
        val moved = files.filter { it.exists() }.mapIndexed { i, f ->
            val slot = File(dir, i.toString()).apply { mkdirs() }
            val target = File(slot, f.name)
            relocate(f, target)
            f to target
        }
        return Batch(dir, moved)
    }

    fun restore(batch: Batch) {
        batch.moved.forEach { (original, trashed) -> if (trashed.exists() && !original.exists()) relocate(trashed, original) }
        batch.dir.deleteRecursively()
    }

    fun purge(batch: Batch) {
        batch.dir.deleteRecursively()
    }

    fun purgeAll() {
        root.deleteRecursively()
    }

    private fun relocate(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (from.renameTo(to)) return
        from.copyRecursively(to, overwrite = true)
        from.deleteRecursively()
    }
}
