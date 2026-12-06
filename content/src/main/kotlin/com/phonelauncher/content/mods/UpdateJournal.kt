package com.phonelauncher.content.mods

import java.io.File

/**
 * Notes for updates that put a new file in before removing the old one, so an update the process was killed in the
 * middle of is finished on the next start and the game never sees two versions. One entry per update in flight, named
 * by the new file's SHA-1 and holding the folder, relative to the game folder, and the old file's name.
 */
object UpdateJournal {
    const val DIR = "pending-updates"

    private const val DISABLED = DefaultModInstaller.DISABLED

    /** Call before the new file goes into [dir], which is inside [gameDir]; delete the returned entry once the swap is done. */
    fun record(gameDir: File, dir: File, newFile: File, oldFileName: String): File {
        val relative = dir.relativeTo(gameDir).invariantSeparatorsPath
        require(relative.isNotEmpty() && !relative.startsWith("..")) { "$dir is not inside $gameDir" }
        val journal = File(gameDir, DIR).apply { mkdirs() }
        return File(journal, DefaultModInstaller.sha1(newFile)).apply { writeText("$relative\n${oldFileName.removeSuffix(DISABLED)}") }
    }

    /**
     * Where the new file made it in, removes the old one, on or off, and then calls [replaced] with the folder and both
     * names; where it didn't, the old one stays. An entry is dropped only after [replaced] returns, so a failure there is
     * tried again on the next start.
     */
    fun finish(gameDir: File, replaced: (folder: String, oldName: String, newName: String) -> Unit = { _, _, _ -> }) {
        val journal = File(gameDir, DIR)
        val entries = journal.listFiles().orEmpty()
        if (entries.isEmpty()) return
        val root = gameDir.canonicalFile.toPath()
        for (entry in entries) {
            val lines = entry.readText().lines()
            val folder = lines.getOrNull(0).orEmpty().trim()
            val oldName = lines.getOrNull(1).orEmpty().trim()
            val dir = File(gameDir, folder).canonicalFile
            val names = setOf(oldName, oldName + DISABLED)
            val sane = folder.isNotEmpty() && oldName.isNotEmpty() && File(oldName).name == oldName && dir.toPath().startsWith(root) && dir.toPath() != root
            val landed = if (sane) dir.listFiles().orEmpty().firstOrNull { it.isFile && it.name !in names && DefaultModInstaller.sha1(it) == entry.name } else null
            if (landed != null) {
                names.forEach { File(dir, it).delete() }
                replaced(folder, oldName, landed.name.removeSuffix(DISABLED))
            }
            entry.delete()
        }
        journal.delete()
    }
}
