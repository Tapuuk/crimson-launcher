package com.phonelauncher.core.storage

import android.content.Context
import androidx.room.Room
import com.phonelauncher.core.storage.db.FixRecordDao
import com.phonelauncher.core.storage.db.InstanceDao
import com.phonelauncher.core.storage.db.LaunchOutcomeDao
import com.phonelauncher.core.storage.db.LauncherDatabase
import com.phonelauncher.core.storage.db.PhoneSafeDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): LauncherDatabase =
        Room.databaseBuilder(context, LauncherDatabase::class.java, LauncherDatabase.NAME).build()

    @Provides
    fun instanceDao(db: LauncherDatabase): InstanceDao = db.instanceDao()

    @Provides
    fun launchOutcomeDao(db: LauncherDatabase): LaunchOutcomeDao = db.launchOutcomeDao()

    @Provides
    fun fixRecordDao(db: LauncherDatabase): FixRecordDao = db.fixRecordDao()

    @Provides
    fun phoneSafeDao(db: LauncherDatabase): PhoneSafeDao = db.phoneSafeDao()
}
