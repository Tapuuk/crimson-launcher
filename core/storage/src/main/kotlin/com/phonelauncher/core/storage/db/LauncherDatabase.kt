package com.phonelauncher.core.storage.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [InstanceEntity::class, LaunchOutcomeEntity::class, FixRecordEntity::class, PlayTimeSessionEntity::class, PhoneSafeEntity::class],
    version = 6,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6)],
)
abstract class LauncherDatabase : RoomDatabase() {
    abstract fun instanceDao(): InstanceDao
    abstract fun launchOutcomeDao(): LaunchOutcomeDao
    abstract fun fixRecordDao(): FixRecordDao
    abstract fun phoneSafeDao(): PhoneSafeDao

    companion object {
        const val NAME = "launcher.db"
    }
}
