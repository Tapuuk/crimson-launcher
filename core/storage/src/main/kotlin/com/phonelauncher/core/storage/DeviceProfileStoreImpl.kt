package com.phonelauncher.core.storage

import com.phonelauncher.core.model.IoDispatcher
import android.content.Context
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.storage.db.StorageJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps the last device profile as JSON. A missing, unreadable or older-schema file loads as null. */
@Singleton
class DeviceProfileStoreImpl internal constructor(
    private val file: () -> File,
    private val io: CoroutineDispatcher,
) : DeviceProfileStore {

    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher) :
        this({ File(context.filesDir, "device_profile.json") }, io)

    private data class CachedProfile(val length: Long, val modified: Long, val profile: DeviceProfile?)

    private val mutex = Mutex()
    @Volatile private var cached: CachedProfile? = null

    override suspend fun load(): DeviceProfile? = mutex.withLock {
        withContext(io) {
            val f = file()
            if (!f.isFile) {
                cached = null
                return@withContext null
            }
            val length = f.length()
            val modified = f.lastModified()
            cached?.takeIf { it.length == length && it.modified == modified }?.let { return@withContext it.profile }
            val loaded = try {
                StorageJson.decodeFromString(DeviceProfile.serializer(), f.readText())
                    .takeIf { it.schemaVersion == DeviceProfile.SCHEMA_VERSION }
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IOException) {
                null
            }
            cached = CachedProfile(length, modified, loaded)
            loaded
        }
    }

    override suspend fun save(profile: DeviceProfile): Unit = mutex.withLock {
        withContext(io) {
            val f = file()
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(StorageJson.encodeToString(DeviceProfile.serializer(), profile))
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            cached = CachedProfile(
                f.length(),
                f.lastModified(),
                profile.takeIf { it.schemaVersion == DeviceProfile.SCHEMA_VERSION },
            )
            Unit
        }
    }
}
