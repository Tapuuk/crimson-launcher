package com.phonelauncher.compat.history

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

@Entity(tableName = "mod_outcome", indices = [Index(value = ["deviceKey", "modKey"])])
data class ModOutcomeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val schemaVersion: Int,
    val deviceKey: String,
    val modKey: String,
    val modVersion: String?,
    val minecraftVersion: String,
    val loader: String,
    val renderer: String,
    val graphicsApi: String,
    val result: String,
    val atEpochMs: Long,
)

@Dao
interface ModOutcomeDao {
    @Insert
    suspend fun insert(row: ModOutcomeEntity): Long

    @Query("SELECT * FROM mod_outcome WHERE deviceKey = :deviceKey AND modKey = :modKey ORDER BY atEpochMs DESC, id DESC")
    suspend fun forMod(deviceKey: String, modKey: String): List<ModOutcomeEntity>
}

@Database(entities = [ModOutcomeEntity::class], version = 1, exportSchema = true)
abstract class CompatDatabase : RoomDatabase() {
    abstract fun outcomes(): ModOutcomeDao

    companion object {
        const val NAME = "compat.db"
    }
}
