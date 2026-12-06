package com.phonelauncher.content.mods

import java.io.File

/** SHA-1 of mod files, kept while a file's size and modified time stay the same; turning it on or off keeps both. */
internal class Sha1Cache(private val maxEntries: Int = MAX_ENTRIES) {
    private data class Entry(val size: Long, val modified: Long, val sha1: String)

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }

    fun of(file: File, size: Long = file.length(), modified: Long = file.lastModified()): String {
        val key = keyOf(file)
        synchronized(lock) {
            entries[key]?.takeIf { it.size == size && it.modified == modified }?.let { return it.sha1 }
        }
        val sha1 = DefaultModInstaller.sha1(file)
        synchronized(lock) {
            entries[key] = Entry(size, modified, sha1)
        }
        return sha1
    }

    fun put(file: File, sha1: String, size: Long = file.length(), modified: Long = file.lastModified()) {
        val key = keyOf(file)
        synchronized(lock) {
            entries[key] = Entry(size, modified, sha1)
        }
    }

    fun remove(file: File) {
        val key = keyOf(file)
        synchronized(lock) {
            entries.remove(key)
        }
    }

    private fun keyOf(file: File): String = file.path.removeSuffix(DefaultModInstaller.DISABLED)

    private companion object {
        const val MAX_ENTRIES = 2048
    }
}
