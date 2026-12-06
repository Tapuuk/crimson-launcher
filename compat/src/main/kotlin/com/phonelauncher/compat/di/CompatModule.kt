package com.phonelauncher.compat.di

import android.content.Context
import androidx.room.Room
import com.phonelauncher.compat.history.CompatDatabase
import com.phonelauncher.compat.history.ModOutcomeDao
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.scan.ScanClock
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CompatModule {
    const val RULES_ASSET = "compat/rules.json"

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): CompatDatabase =
        Room.databaseBuilder(context, CompatDatabase::class.java, CompatDatabase.NAME).build()

    @Provides
    fun outcomeDao(db: CompatDatabase): ModOutcomeDao = db.outcomes()

    @Provides
    fun scanClock(): ScanClock = ScanClock { System.nanoTime() }

    @Provides
    fun rulesSource(@ApplicationContext context: Context): RulesSource =
        RulesSource { context.assets.open(RULES_ASSET) }
}
