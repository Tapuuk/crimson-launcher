package com.phonelauncher.core.storage

import com.phonelauncher.core.model.IoDispatcher
import android.util.Log
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.storage.db.InstanceDao
import com.phonelauncher.core.storage.db.mapValid
import com.phonelauncher.core.storage.db.toEntity
import com.phonelauncher.core.storage.db.toModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InstanceRepositoryImpl @Inject constructor(
    private val dao: InstanceDao,
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) : InstanceRepository {

    private val trashPurged = AtomicBoolean(false)
    private val edits = Mutex()
    private val cache = ConcurrentHashMap<String, Instance>()
    private val cacheLock = Any()

    /** Bumped around every write, so a read that started before it can't put an old row back in [cache]. */
    private val writes = AtomicLong()
    private val folderIcons = ConcurrentHashMap<String, Pair<String, IconFrame?>>()
    private val trashDir get() = File(paths.root, "trash")

    override fun instances(): Flow<List<Instance>> = dao.observeAll()
        .onStart { if (trashPurged.compareAndSet(false, true)) purgeTrash() }
        .map { rows ->
            // The query may have run before a write that already landed, so its rows never refill the cache.
            rows.mapValid("instance") { it.toModel() }.also { list ->
                val activeIds = list.mapTo(HashSet(list.size)) { it.id }
                cache.keys.retainAll(activeIds)
            }
        }

    override suspend fun get(id: String): Instance? {
        cache[id]?.let { return it }
        val seen = writes.get()
        val loaded = dao.get(id)?.let { row -> listOf(row).mapValid("instance") { it.toModel() }.firstOrNull() } ?: return null
        synchronized(cacheLock) { if (writes.get() == seen) cache[id] = loaded }
        return loaded
    }

    private inline fun <T> written(id: String, write: () -> T): T {
        writes.incrementAndGet()
        try {
            return write()
        } finally {
            synchronized(cacheLock) {
                writes.incrementAndGet()
                cache.remove(id)
            }
        }
    }

    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): Instance {
        val instance = Instance(
            id = UUID.randomUUID().toString(),
            name = name,
            minecraftVersion = minecraftVersion,
            loader = loader,
            loaderVersion = loaderVersion,
            createdAtEpochMs = System.currentTimeMillis(),
            modpackSource = modpackSource,
        )
        withContext(io) {
            val modsDir = paths.modsDir(instance.id)
            if (!modsDir.isDirectory && !modsDir.mkdirs()) throw IOException("Could not create $modsDir")
            writeFolderIcon(instance)
        }
        try {
            written(instance.id) { dao.insert(instance.toEntity()) }
        } catch (e: Exception) {
            folderIcons.remove(instance.id)
            withContext(io) { paths.gameDir(instance.id).deleteRecursively() }
            throw e
        }
        cache[instance.id] = instance
        return instance
    }

    override suspend fun update(instance: Instance) {
        val changed = written(instance.id) { dao.updateKeepingPlayTime(instance.toEntity()) }
        require(changed == 1) { "No instance with id ${instance.id}" }
        withContext(io) { writeFolderIcon(instance) }
    }

    override suspend fun edit(id: String, change: (Instance) -> Instance): Instance? = edits.withLock { super.edit(id, change) }

    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean =
        written(id) { dao.addSessionPlayTime(id, sessionId, ms) }

    /** The icon key also lives in the instance folder, so a rebuild from the folders keeps it. */
    fun folderIcon(id: String): String? = try {
        Json.parseToJsonElement(File(paths.gameDir(id), META_FILE).readText()).jsonObject["icon"]?.jsonPrimitive?.content
    } catch (e: Exception) {
        null
    }

    private fun folderMeta(id: String): Pair<String, IconFrame?>? = try {
        val obj = Json.parseToJsonElement(File(paths.gameDir(id), META_FILE).readText()).jsonObject
        val icon = obj["icon"]?.jsonPrimitive?.content ?: return null
        val frame = obj["iconFrame"]?.jsonPrimitive?.content?.let { runCatching { IconFrame.valueOf(it) }.getOrNull() }
        icon to frame
    } catch (e: Exception) {
        null
    }

    private fun writeFolderIcon(instance: Instance) {
        val target = instance.icon to instance.iconFrame
        if (folderIcons[instance.id] == target) return
        val existing = folderMeta(instance.id)
        if (existing == target) {
            folderIcons[instance.id] = target
            return
        }
        val dir = paths.gameDir(instance.id)
        if (!dir.isDirectory) return
        val tmp = File(dir, "$META_FILE.tmp")
        try {
            val json = buildJsonObject {
                put("icon", JsonPrimitive(instance.icon))
                instance.iconFrame?.let { put("iconFrame", JsonPrimitive(it.name)) }
            }
            tmp.writeText(json.toString())
            if (tmp.renameTo(File(dir, META_FILE))) {
                folderIcons[instance.id] = target
            } else {
                Log.w(TAG, "Could not write $META_FILE")
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not write $META_FILE", e)
        } finally {
            tmp.delete()
        }
    }

    override suspend fun delete(id: String) {
        written(id) { dao.deleteWithFixRecords(id) }
        folderIcons.remove(id)
        withContext(io) {
            removeOrTrash(paths.gameDir(id), File(trashDir, "$id/game"))
            removeOrTrash(paths.sessionsDir(id), File(trashDir, "$id/sessions"))
        }
    }

    /** Deletes what earlier deletes moved to the trash; whatever still fails stays for the next start. */
    suspend fun purgeTrash() = withContext(io) {
        trashDir.listFiles()?.forEach { entry ->
            if (!entry.deleteRecursively()) Log.w(TAG, "Could not empty trash entry ${entry.name}")
        }
    }

    private fun removeOrTrash(dir: File, trashTarget: File) {
        if (!dir.exists() || dir.deleteRecursively()) return
        trashTarget.parentFile?.mkdirs()
        val target = if (trashTarget.exists()) File(trashTarget.path + "-" + System.nanoTime()) else trashTarget
        if (!dir.renameTo(target)) Log.w(TAG, "Could not delete or move ${dir.name}")
    }

    companion object {
        private const val TAG = "InstanceRepository"
        /** The instance record kept in the instance folder. */
        const val META_FILE = "instance.json"
    }
}
