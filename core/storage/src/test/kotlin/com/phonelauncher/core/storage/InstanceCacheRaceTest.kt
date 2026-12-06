package com.phonelauncher.core.storage

import androidx.room.Room
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.storage.db.InstanceDao
import com.phonelauncher.core.storage.db.InstanceEntity
import com.phonelauncher.core.storage.db.LauncherDatabase
import com.phonelauncher.core.storage.db.toEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** A read that started before a write must not put the old row back in the cache. */
@RunWith(RobolectricTestRunner::class)
class InstanceCacheRaceTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: LauncherDatabase
    private lateinit var dao: SlowDao
    private lateinit var instances: InstanceRepositoryImpl

    private val original = Instance(id = "abc", name = "Old", minecraftVersion = "1.21.4", loader = Loader.VANILLA, loaderVersion = null, createdAtEpochMs = 1)

    private class SlowDao(private val real: InstanceDao) : InstanceDao by real {
        var stale: List<InstanceEntity>? = null
        var gate: CompletableDeferred<Unit>? = null
        val reading = CompletableDeferred<Unit>()

        override fun observeAll(): Flow<List<InstanceEntity>> = stale?.let { flowOf(it) } ?: real.observeAll()

        override suspend fun get(id: String): InstanceEntity? {
            val row = real.get(id)
            gate?.let {
                gate = null
                reading.complete(Unit)
                it.await()
            }
            return row
        }
    }

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LauncherDatabase::class.java).build()
        dao = SlowDao(db.instanceDao())
        instances = InstanceRepositoryImpl(dao, LauncherPathsImpl({ tmp.root.resolve("files") }, Dispatchers.IO), Dispatchers.IO)
        db.instanceDao().insert(original.toEntity())
    }

    @After fun tearDown() = db.close()

    @Test
    fun aListQueriedBeforeAnUpdateDoesNotBringTheOldNameBack() = runBlocking {
        dao.stale = listOf(original.toEntity())
        instances.update(original.copy(name = "New"))
        instances.instances().first()
        assertEquals("New", instances.get("abc")?.name)
    }

    @Test
    fun aListQueriedBeforeADeleteDoesNotBringTheInstanceBack() = runBlocking {
        dao.stale = listOf(original.toEntity())
        instances.delete("abc")
        instances.instances().first()
        assertNull(instances.get("abc"))
    }

    @Test
    fun aGetThatReadBeforeAnUpdateDoesNotCacheTheOldRow() = runBlocking {
        val gate = CompletableDeferred<Unit>().also { dao.gate = it }
        val slow = async(Dispatchers.IO) { instances.get("abc") }
        dao.reading.await()
        instances.update(original.copy(name = "New"))
        gate.complete(Unit)
        assertEquals("Old", slow.await()?.name)
        assertEquals("New", instances.get("abc")?.name)
    }

    @Test
    fun playTimeAddedDuringARead() = runBlocking {
        val gate = CompletableDeferred<Unit>().also { dao.gate = it }
        val slow = async(Dispatchers.IO) { instances.get("abc") }
        dao.reading.await()
        instances.addPlayTime("abc", "s1", 5_000)
        gate.complete(Unit)
        slow.await()
        assertEquals(5_000L, instances.get("abc")?.playTimeMs)
    }
}
