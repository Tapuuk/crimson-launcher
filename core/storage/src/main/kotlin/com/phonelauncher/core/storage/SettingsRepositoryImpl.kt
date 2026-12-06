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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
        .map { decode(it[KEY]) ?: AppSettings() }
        .distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val raw = prefs[KEY]
            val current = decode(raw)
            // Nothing in it could be read, so it is set aside rather than lost to the defaults written next.
            if (raw != null && current == null) prefs[UNREADABLE_KEY] = raw
            prefs[KEY] = SettingsJson.encodeToString(AppSettings.serializer(), transform(current ?: AppSettings()))
        }
    }

    /** Keeps every readable field: a bad or unknown value only puts its own field back to the default. Null when nothing is readable. */
    private fun decode(json: String?): AppSettings? {
        if (json == null) return AppSettings()
        tryDecode { SettingsJson.decodeFromString(AppSettings.serializer(), json) }?.let { return it }
        val obj = tryDecode { SettingsJson.parseToJsonElement(json) } as? JsonObject ?: return null
        val kept = readable(obj) { tryDecode { SettingsJson.decodeFromJsonElement(AppSettings.serializer(), it) } != null }
        return tryDecode { SettingsJson.decodeFromJsonElement(AppSettings.serializer(), kept) }
    }

    /** The fields of [obj] that [decodes] accepts alone; a nested object that fails keeps its own readable fields. */
    private fun readable(obj: JsonObject, decodes: (JsonObject) -> Boolean): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, value) in obj) {
            val alone: (JsonElement) -> JsonObject = { JsonObject(mapOf(key to it)) }
            when {
                decodes(alone(value)) -> out[key] = value
                value is JsonObject -> out[key] = readable(value) { decodes(alone(it)) }
            }
        }
        return JsonObject(out)
    }

    private inline fun <T> tryDecode(block: () -> T): T? = try {
        block()
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        val KEY = stringPreferencesKey("app_settings")
        val UNREADABLE_KEY = stringPreferencesKey("app_settings_unreadable")
        val SettingsJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }
    }
}
