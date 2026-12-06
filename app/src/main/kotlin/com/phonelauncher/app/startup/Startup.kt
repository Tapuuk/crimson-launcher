package com.phonelauncher.app.startup

import com.phonelauncher.app.share.ShareFiles
import android.util.Log
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.di.DemoFakes
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.instance.InstanceOps
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.app.ui.instance.packs.PackUpdates
import com.phonelauncher.app.update.UpdateManager
import com.phonelauncher.app.work.InstallCleanup
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.crashdoctor.DefaultFixApplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Optional
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.jvm.optionals.getOrNull

/**
 * Work done once per process, off the main thread. Screens wait for [awaitFolders]; workers wait
 * for [awaitMaintenance] so the unfinished-install sweep never races an install that is starting.
 */
@Singleton
class Startup @Inject constructor(
    private val paths: LauncherPaths,
    private val settings: SettingsRepository,
    private val sessions: SessionStore,
    private val importer: Provider<DefaultModpackImporter>,
    private val fixApplier: Provider<DefaultFixApplier>,
    private val instances: InstanceRepository,
    private val changes: GameFilesChanges,
    private val demo: Optional<DemoFakes>,
    private val installCleanup: Provider<InstallCleanup>,
    private val playTime: PlayTimeCredits,
    private val instanceOps: Provider<InstanceOps>,
    @param:AppScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val updates: Provider<UpdateManager>? = null,
) {
    private val folders = CompletableDeferred<Unit>()
    private val maintenance = CompletableDeferred<Unit>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch(io) {
            step("folders") { paths.ensureCreated() }
            folders.complete(Unit)
            if (demo.getOrNull()?.active != true) {
                // Before the sweep, which would delete a game an interrupted update left marked as not installed.
                step("modpack update recovery") { importer.get().recoverUpdates() }
                step("modpack sweep") { importer.get().sweepUnfinished() }
                step("unfinished copies and deletes") { instanceOps.get().cleanUpAfterKill() }
                step("unfinished updates") { instances.instances().first().forEach { PackUpdates.finishInterrupted(paths.gameDir(it.id)) } }
                // Before retention, so a session played while the launcher was killed counts before it is deleted.
                step("play time") { playTime.creditAll(scope) }
                step("session retention") {
                    val s = settings.settings.first()
                    sessions.applyRetention(s.keepSessions, s.keepSessionsMb * 1024L * 1024L)
                }
                step("fix backups") { fixApplier.get().pruneBackups() }
                step("incoming files") { dropStaleIncoming() }
                step("scan cache") { dropStaleScanCache() }
                step("world staging") { sweepWorldStaging() }
                step("share folder") { ShareFiles.prune(paths.cacheDir.resolve("share"), System.currentTimeMillis()) }
            }
            maintenance.complete(Unit)
        }
        scope.launch(io) { step("install cleanup") { installCleanup.get().watch() } }
        if (demo.getOrNull()?.active != true) scope.launch(io) { step("update check") { updates?.get()?.checkOnStart() } }
        scope.launch(io) {
            // The Files app lists games by name, so it reloads when one is added, renamed or removed.
            step("game list watch") {
                instances.instances().map { list -> list.map { it.id to it.name } }.distinctUntilChanged().drop(1)
                    .collect { changes.changed() }
            }
        }
    }

    suspend fun awaitFolders() = folders.await()

    /** Opened files are placed within seconds; anything a day old was left by a copy that never finished. */
    private fun dropStaleIncoming() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        paths.cacheDir.resolve("incoming").listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    private fun dropStaleScanCache() {
        val cutoff = System.currentTimeMillis() - SCAN_STALE_MS
        paths.cacheDir.resolve("scan").listFiles()?.filter { entry ->
            entry.lastModified() < cutoff && entry.walkTopDown().all { it.lastModified() < cutoff }
        }?.forEach { it.deleteRecursively() }
    }

    private suspend fun sweepWorldStaging() {
        paths.cacheDir.resolve("world-import").deleteRecursively()
        paths.cacheDir.resolve("world-export").deleteRecursively()
        instances.instances().first().forEach { WorldStore(paths.gameDir(it.id)).sweepStaging() }
    }

    suspend fun awaitMaintenance() = maintenance.await()

    private suspend fun step(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Startup step '$name' failed", e)
        }
    }

    private companion object {
        const val TAG = "Startup"
        const val SCAN_STALE_MS = 60 * 60 * 1000L
    }
}
