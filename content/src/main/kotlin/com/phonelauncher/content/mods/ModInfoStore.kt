package com.phonelauncher.content.mods

import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModMetadata
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ModInfo(val metadata: ModMetadata? = null, val verdict: CompatVerdict? = null)

@Serializable
internal data class ModInfoFile(
    val schemaVersion: Int = 1,
    val mods: Map<String, ModInfo> = emptyMap(),
    /** The [com.phonelauncher.core.model.CompatChecker.stamp] the verdicts were last all checked under. */
    val compatStamp: String? = null,
)

/**
 * What the launcher knew about each installed mod file when it put it there (metadata and the compatibility verdict),
 * keyed by the file's SHA-1, at `<instancesDir>/<instanceId>/mod-info.json`.
 */
@Singleton
class ModInfoStore @Inject constructor(
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private data class CachedInfo(val exists: Boolean, val length: Long, val modified: Long, val file: ModInfoFile)

    private val lock = Mutex()
    private val cache = ConcurrentHashMap<String, CachedInfo>()

    fun file(instanceId: String): File = File(File(paths.instancesDir, instanceId), FILE_NAME)

    suspend fun load(instanceId: String): Map<String, ModInfo> = withContext(io) { read(instanceId).mods }

    suspend fun compatStamp(instanceId: String): String? = withContext(io) { read(instanceId).compatStamp }

    suspend fun setCompatStamp(instanceId: String, stamp: String?) {
        lock.withLock {
            withContext(io) {
                val current = read(instanceId)
                if (current.compatStamp != stamp) write(instanceId, current.copy(compatStamp = stamp))
            }
        }
    }

    /** Adds or replaces entries; a verdict already saved for a hash stays when the new entry has none. */
    suspend fun put(instanceId: String, entries: Map<String, ModInfo>) {
        if (entries.isEmpty()) return
        lock.withLock {
            withContext(io) {
                val current = read(instanceId)
                val merged = current.mods + entries.map { (sha1, info) ->
                    val key = sha1.lowercase()
                    key to info.copy(verdict = info.verdict ?: current.mods[key]?.verdict)
                }
                write(instanceId, current.copy(mods = merged))
            }
        }
    }

    /** Drops the metadata of [sha1s], keeping their verdicts. */
    suspend fun forget(instanceId: String, sha1s: Collection<String>) {
        val keys = sha1s.map(String::lowercase).toSet()
        if (keys.isEmpty()) return
        lock.withLock {
            withContext(io) {
                val current = read(instanceId)
                val kept = current.mods.mapNotNull { (sha1, info) ->
                    when {
                        sha1 !in keys -> sha1 to info
                        info.verdict != null -> sha1 to info.copy(metadata = null)
                        else -> null
                    }
                }.toMap()
                if (kept != current.mods) write(instanceId, current.copy(mods = kept))
            }
        }
    }

    private fun write(instanceId: String, data: ModInfoFile) {
        val f = file(instanceId)
        AtomicFiles.write(f, ContentJson.encodeToString(ModInfoFile.serializer(), data))
        cache[instanceId] = CachedInfo(true, f.length(), f.lastModified(), data)
    }

    private fun read(instanceId: String): ModInfoFile {
        val f = file(instanceId)
        val exists = f.isFile
        if (!exists) {
            cache[instanceId] = CachedInfo(false, 0L, 0L, ModInfoFile())
            return ModInfoFile()
        }
        val length = f.length()
        val modified = f.lastModified()
        cache[instanceId]?.takeIf { it.exists && it.length == length && it.modified == modified }?.let { return it.file }
        val data = runCatching { ContentJson.decodeFromString(ModInfoFile.serializer(), f.readText()) }.getOrDefault(ModInfoFile())
        cache[instanceId] = CachedInfo(true, length, modified, data)
        return data
    }

    companion object {
        const val FILE_NAME = "mod-info.json"
    }
}
