package com.phonelauncher.app.ui.icons

import android.content.Context
import android.net.Uri
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.SavedIcon
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.InputStream
import javax.inject.Inject

/** Sets an instance's icon and manages the persistent icon library. Each change returns false when it fails or the instance is gone. */
class InstanceIconChanger(
    private val instances: InstanceRepository,
    private val store: InstanceIconStore,
    private val io: CoroutineDispatcher,
    private val open: (Uri) -> InputStream?,
) {
    @Inject constructor(
        instances: InstanceRepository,
        store: InstanceIconStore,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(instances, store, io, { context.contentResolver.openInputStream(it) })

    val savedIcons: Flow<List<SavedIcon>> get() = store.savedIcons()

    suspend fun refreshSaved() = store.refreshSaved()

    fun savedKeyForLegacy(instanceId: String): String? = store.savedKeyForLegacy(instanceId)

    suspend fun set(instanceId: String, key: String): Boolean = guarded {
        val current = instances.get(instanceId) ?: return@guarded false
        val isLegacy = InstanceIcon.isFile(current.icon) && InstanceIcon.savedId(current.icon) == null
        val importedKey = if (isLegacy) store.importLegacy(instanceId) else null
        val updated = instances.edit(instanceId) { it.copy(icon = key) } ?: return@guarded false
        if (importedKey != null && updated.icon != current.icon) {
            withContext(io) { store.file(instanceId).delete() }
        }
        true
    }

    /** Saves the picked image into the icon library, square and small, then points the instance at it. */
    suspend fun setImage(instanceId: String, uri: Uri): Boolean = guarded {
        val current = instances.get(instanceId) ?: return@guarded false
        val isLegacy = InstanceIcon.isFile(current.icon) && InstanceIcon.savedId(current.icon) == null
        val importedKey = if (isLegacy) store.importLegacy(instanceId) else null
        val key = withContext(io) { open(uri)?.use { store.save(instanceId, it) } } ?: return@guarded false
        val updated = instances.edit(instanceId) { it.copy(icon = key) } ?: return@guarded false
        if (importedKey != null && updated.icon != current.icon) {
            withContext(io) { store.file(instanceId).delete() }
        }
        true
    }

    /** Saves a picked image into the shared icon library and returns its key, or null when it can't be read. */
    suspend fun saveToLibrary(uri: Uri): String? = try {
        withContext(io) { open(uri)?.use { store.save("", it) } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Deletes a saved image from the icon library and resets any instance using it back to the default icon. */
    suspend fun deleteSaved(key: String): Boolean = guarded {
        store.refreshSaved()
        val affected = instances.instances().first().filter {
            it.icon == key || (InstanceIcon.isFile(it.icon) && store.savedKeyForLegacy(it.id) == key)
        }.map { it.id }
        val deleted = store.deleteSaved(key)
        evictCachedIcon(key, affected)
        if (deleted) {
            for (id in affected) {
                instances.edit(id) { inst ->
                    if (inst.icon == key || (InstanceIcon.isFile(inst.icon) && InstanceIcon.savedId(inst.icon) == null)) {
                        inst.copy(icon = InstanceIcon.DEFAULT)
                    } else {
                        inst
                    }
                }
            }
        }
        deleted
    }

    /** Sets the Material 3 Expressive frame shape for an instance's icon; null restores the loader default. */
    suspend fun setFrame(instanceId: String, frame: IconFrame?): Boolean = guarded {
        instances.edit(instanceId) { it.copy(iconFrame = frame) } != null
    }

    private inline fun guarded(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
