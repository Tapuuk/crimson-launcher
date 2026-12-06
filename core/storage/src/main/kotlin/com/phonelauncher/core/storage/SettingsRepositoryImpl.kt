package com.phonelauncher.core.storage

import com.phonelauncher.core.model.IoDispatcher
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.InterProcessCoordinator
import androidx.datastore.core.createMultiProcessCoordinator
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.storage.db.StorageJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores [AppSettings] as one JSON value, so new fields only need a default in the data class. The launcher and the
 * game's process share the file, and each sees the other's changes as they happen.
 */
@Singleton
class SettingsRepositoryImpl internal constructor(
    produceFile: () -> File,
    io: CoroutineDispatcher,
    coordinator: (File) -> InterProcessCoordinator = { createMultiProcessCoordinator(io, it) },
) : SettingsRepository {

    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher) :
        this({ context.preferencesDataStoreFile("settings") }, io)

    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        storage = FileStorage(PreferencesFileSerializer, coordinator, produceFile),
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        migrations = emptyList(),
        scope = CoroutineScope(io + SupervisorJob()),
    )

    override val settings: Flow<AppSettings> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { decode(it[KEY]) }
        .distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { it[KEY] = StorageJson.encodeToString(AppSettings.serializer(), transform(decode(it[KEY]))) }
    }

    private fun decode(json: String?): AppSettings {
        if (json == null) return AppSettings()
        return try {
            StorageJson.decodeFromString(AppSettings.serializer(), json)
        } catch (_: SerializationException) {
            AppSettings()
        } catch (_: IllegalArgumentException) {
            AppSettings()
        }
    }

    private companion object {
        val KEY = stringPreferencesKey("app_settings")
    }
}
