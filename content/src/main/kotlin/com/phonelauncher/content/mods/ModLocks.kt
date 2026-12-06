package com.phonelauncher.content.mods

import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The project when known, so a lock survives a version change; else the file's hash. */
val InstalledMod.lockKey: String get() = metadata?.projectId ?: sha1

@Serializable
internal data class ModLocksFile(val locked: Set<String> = emptySet())

/** Mods the update check skips ("Lock updates"), at `<instancesDir>/<instanceId>/mod-locks.json`. */
@Singleton
class ModLocks @Inject constructor(
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private data class CachedLocks(val exists: Boolean, val length: Long, val modified: Long, val locked: Set<String>)

    private val lock = Mutex()
    private val cache = ConcurrentHashMap<String, CachedLocks>()

    private fun file(instanceId: String) = File(File(paths.instancesDir, instanceId), "mod-locks.json")

    suspend fun load(instanceId: String): Set<String> = withContext(io) { read(instanceId) }

    suspend fun set(instanceId: String, keys: Collection<String>, locked: Boolean) = lock.withLock {
        withContext(io) {
            val current = read(instanceId)
            val next = if (locked) current + keys else current - keys.toSet()
            if (next != current) {
                val f = file(instanceId)
                AtomicFiles.write(f, ContentJson.encodeToString(ModLocksFile.serializer(), ModLocksFile(next)))
                cache[instanceId] = CachedLocks(true, f.length(), f.lastModified(), next)
            }
        }
    }

    private fun read(instanceId: String): Set<String> {
        val f = file(instanceId)
        val exists = f.isFile
        if (!exists) {
            cache[instanceId] = CachedLocks(false, 0L, 0L, emptySet())
            return emptySet()
        }
        val length = f.length()
        val modified = f.lastModified()
        cache[instanceId]?.takeIf { it.exists && it.length == length && it.modified == modified }?.let { return it.locked }
        val locked = runCatching { ContentJson.decodeFromString(ModLocksFile.serializer(), f.readText()).locked }.getOrDefault(emptySet())
        cache[instanceId] = CachedLocks(true, length, modified, locked)
        return locked
    }
}
