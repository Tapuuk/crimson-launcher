package com.phonelauncher.core.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface InstanceDao {
    @Query("SELECT * FROM instances ORDER BY COALESCE(lastPlayedEpochMs, createdAtEpochMs) DESC, name")
    fun observeAll(): Flow<List<InstanceEntity>>

    @Query("SELECT * FROM instances WHERE id = :id")
    suspend fun get(id: String): InstanceEntity?

    @Insert
    suspend fun insert(entity: InstanceEntity)

    @Update
    suspend fun update(entity: InstanceEntity): Int

    @Transaction
    suspend fun updateKeepingPlayTime(entity: InstanceEntity): Int {
        val current = get(entity.id) ?: return 0
        return update(entity.copy(playTimeMs = current.playTimeMs))
    }

    @Query("UPDATE instances SET playTimeMs = playTimeMs + :ms WHERE id = :id")
    suspend fun addPlayTime(id: String, ms: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markCounted(entity: PlayTimeSessionEntity): Long

    /** Adds [ms] unless [sessionId] was already counted; the mark and the sum change together. */
    @Transaction
    suspend fun addSessionPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        if (get(id) == null || markCounted(PlayTimeSessionEntity(id, sessionId)) == -1L) return false
        if (ms > 0) addPlayTime(id, ms)
        return true
    }

    @Query("DELETE FROM play_time_sessions WHERE instanceId = :id")
    suspend fun deleteCounted(id: String)

    @Query("DELETE FROM instances WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM fix_records WHERE instanceId = :id")
    suspend fun deleteFixRecords(id: String)

    @Query("DELETE FROM phone_safe WHERE instanceId = :id")
    suspend fun deletePhoneSafe(id: String)

    @Transaction
    suspend fun deleteWithFixRecords(id: String) {
        deleteFixRecords(id)
        deletePhoneSafe(id)
        deleteCounted(id)
        delete(id)
    }
}

@Dao
interface LaunchOutcomeDao {
    @Insert
    suspend fun insert(entity: LaunchOutcomeEntity)

    @Query(
        "DELETE FROM launch_outcomes WHERE deviceKey = :deviceKey AND minecraftVersion = :minecraftVersion " +
            "AND loader = :loader AND rowId NOT IN (SELECT rowId FROM launch_outcomes WHERE deviceKey = :deviceKey " +
            "AND minecraftVersion = :minecraftVersion AND loader = :loader ORDER BY atEpochMs DESC, rowId DESC LIMIT :keep)",
    )
    suspend fun prune(deviceKey: String, minecraftVersion: String, loader: String, keep: Int)

    @Transaction
    suspend fun insertAndPrune(entity: LaunchOutcomeEntity, keep: Int) {
        insert(entity)
        prune(entity.deviceKey, entity.minecraftVersion, entity.loader, keep)
    }

    @Query("SELECT COUNT(*) FROM launch_outcomes")
    suspend fun count(): Int

    @Query(
        "SELECT * FROM launch_outcomes WHERE deviceKey = :deviceKey AND minecraftVersion = :minecraftVersion " +
            "AND loader = :loader ORDER BY atEpochMs DESC, rowId DESC LIMIT :limit",
    )
    suspend fun forDevice(deviceKey: String, minecraftVersion: String, loader: String, limit: Int): List<LaunchOutcomeEntity>
}

@Dao
interface FixRecordDao {
    @Upsert
    suspend fun upsert(entity: FixRecordEntity)

    @Query("SELECT * FROM fix_records WHERE instanceId = :instanceId ORDER BY appliedAtEpochMs DESC")
    suspend fun forInstance(instanceId: String): List<FixRecordEntity>

    @Query("UPDATE fix_records SET undoneAtEpochMs = :atEpochMs WHERE id = :id")
    suspend fun markUndone(id: String, atEpochMs: Long): Int
}

@Dao
interface PhoneSafeDao {
    @Upsert
    suspend fun upsert(entity: PhoneSafeEntity)

    @Query("SELECT * FROM phone_safe WHERE instanceId = :instanceId ORDER BY atEpochMs, `key`")
    fun observe(instanceId: String): Flow<List<PhoneSafeEntity>>

    @Query("SELECT * FROM phone_safe WHERE instanceId = :instanceId ORDER BY atEpochMs, `key`")
    suspend fun forInstance(instanceId: String): List<PhoneSafeEntity>

    @Query("DELETE FROM phone_safe WHERE instanceId = :instanceId AND kind = :kind AND `key` = :key")
    suspend fun delete(instanceId: String, kind: String, key: String)

    @Query("UPDATE phone_safe SET seen = 1 WHERE instanceId = :instanceId")
    suspend fun markSeen(instanceId: String)
}
