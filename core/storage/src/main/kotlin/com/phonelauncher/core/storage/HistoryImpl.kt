package com.phonelauncher.core.storage

import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.PhoneSafeStore
import com.phonelauncher.core.storage.db.FixRecordDao
import com.phonelauncher.core.storage.db.LaunchOutcomeDao
import com.phonelauncher.core.storage.db.PhoneSafeDao
import com.phonelauncher.core.storage.db.mapValid
import com.phonelauncher.core.storage.db.toEntity
import com.phonelauncher.core.storage.db.toModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LaunchHistoryImpl @Inject constructor(private val dao: LaunchOutcomeDao) : LaunchHistory {
    /** Keeps only the newest [KEEP] outcomes per device, version and loader. */
    override suspend fun record(outcome: LaunchOutcome) = dao.insertAndPrune(outcome.toEntity(), KEEP)

    /** Newest first. */
    override suspend fun forDevice(deviceKey: String, minecraftVersion: String, loader: Loader): List<LaunchOutcome> =
        dao.forDevice(deviceKey, minecraftVersion, loader.name, KEEP).mapValid("launch outcome") { it.toModel() }

    companion object {
        const val KEEP = 50
    }
}

@Singleton
class FixHistoryImpl @Inject constructor(private val dao: FixRecordDao) : FixHistory {
    override suspend fun save(record: FixRecord) = dao.upsert(record.toEntity())

    /** Newest first. */
    override suspend fun forInstance(instanceId: String): List<FixRecord> =
        dao.forInstance(instanceId).mapValid("fix record") { it.toModel() }

    override suspend fun markUndone(id: String, atEpochMs: Long) {
        dao.markUndone(id, atEpochMs)
    }
}

@Singleton
class PhoneSafeStoreImpl @Inject constructor(private val dao: PhoneSafeDao) : PhoneSafeStore {
    override fun observe(instanceId: String): Flow<List<PhoneSafeEntry>> =
        dao.observe(instanceId).map { rows -> rows.mapValid("phone-safe entry") { it.toModel() } }

    override suspend fun forInstance(instanceId: String): List<PhoneSafeEntry> =
        dao.forInstance(instanceId).mapValid("phone-safe entry") { it.toModel() }

    override suspend fun save(entry: PhoneSafeEntry) = dao.upsert(entry.toEntity())

    override suspend fun delete(instanceId: String, kind: PhoneSafeKind, key: String) = dao.delete(instanceId, kind.name, key)

    override suspend fun markSeen(instanceId: String) = dao.markSeen(instanceId)
}
