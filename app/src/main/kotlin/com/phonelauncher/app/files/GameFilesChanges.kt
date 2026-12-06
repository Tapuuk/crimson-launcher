package com.phonelauncher.app.files

import com.phonelauncher.core.model.DataPackFolder
import android.content.Context
import android.net.Uri
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.UndoResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Tells an open Files app that the launcher changed a game's files, so it lists them again. */
@Singleton
class GameFilesChanges @Inject constructor(@param:ApplicationContext private val context: Context) {
    /** Notifies every folder [GameFilesProvider] serves; folders register for their descendants. */
    fun changed() {
        context.contentResolver.notifyChange(Uri.parse("content://${GameFilesProvider.authority(context)}/"), null)
    }
}

class NotifyingModInstaller(private val inner: ModInstaller, private val changes: GameFilesChanges) : ModInstaller by inner {
    override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod =
        inner.install(cached, meta, instance, verdict, enabled).also { changes.changed() }

    override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String?): File =
        inner.installDataPack(cached, meta, instance, into, replacing).also { changes.changed() }

    override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) {
        inner.setEnabled(instance, fileName, enabled)
        changes.changed()
    }

    override suspend fun remove(instance: Instance, fileName: String) {
        inner.remove(instance, fileName)
        changes.changed()
    }
}

class NotifyingFixApplier(private val inner: FixApplier, private val changes: GameFilesChanges) : FixApplier by inner {
    override suspend fun apply(instance: Instance, fix: Fix, origin: String): FixRecord =
        inner.apply(instance, fix, origin).also { changes.changed() }

    override suspend fun undo(record: FixRecord): UndoResult = inner.undo(record).also { changes.changed() }
}
