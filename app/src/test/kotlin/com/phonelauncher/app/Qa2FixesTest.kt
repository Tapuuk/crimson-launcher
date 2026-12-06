package com.phonelauncher.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.phonelauncher.app.domain.InstallScan
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.incoming.IncomingKind
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.work.InstallCleanup
import com.phonelauncher.app.work.InstallNotifications
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.ModpackInstallWorker
import com.phonelauncher.app.work.ModpackJob
import com.phonelauncher.app.work.workJson
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackInstallProgress
import com.phonelauncher.core.model.ModpackPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.Optional
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
class Qa2FixesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private fun world() = FakeWorld(tmp.root, CoroutineScope(Dispatchers.IO), Dispatchers.IO).also {
        it.accounts.seed(signedIn = true, offlineUnlocked = false)
    }

    private fun workDir(name: String): File = tmp.newFolder("work-$name").also { dir ->
        val job = ModpackJob(FakeModpackImporter.samplePlan(name), emptySet(), InstanceSettings())
        File(dir, InstallWork.JOB_FILE).writeText(workJson.encodeToString(ModpackJob.serializer(), job))
        File(dir, InstallWork.PACK_FILE).writeBytes(ByteArray(0))
    }

    private fun worker(w: FakeWorld, dir: File, importer: ModpackImporter, mods: ModInstaller = w.mods): ModpackInstallWorker {
        val changes = GameFilesChanges(context)
        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, changes, Optional.empty(), Provider { error("not used") },
            com.phonelauncher.app.launch.PlayTimeCredits(w.instances, w.sessions), Provider { w.ops },
            CoroutineScope(Dispatchers.IO), Dispatchers.IO,
        ).apply { start() }
        return TestListenableWorkerBuilder<ModpackInstallWorker>(context)
            .setInputData(workDataOf("workDir" to dir.path))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    ModpackInstallWorker(
                        appContext, workerParameters, startup, changes, w.gate, importer, w.instances,
                        InstallScan(
                            mods, ModDepsReader(JarModIndex(w.paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.IO), w.paths),
                            com.phonelauncher.app.domain.NewerBuilds(com.phonelauncher.app.domain.ModSources(listOf(w.modRepo)), w.mods, w.modIndex),
                            com.phonelauncher.app.domain.UnobtainableMods(com.phonelauncher.app.domain.ModSources(listOf(w.modRepo))), w.phoneSafe,
                        ),
                        w.recheck,
                        w.edits,
                    )
            })
            .build()
    }

    /** Creates its game, reports progress, then fails without removing the game, like an importer cut off mid-install. */
    private class FailingImporter(private val w: FakeWorld) : ModpackImporter {
        override fun inspect(pack: File, device: DeviceProfile): Flow<ModpackInspection> = emptyFlow()
        override fun install(plan: ModpackPlan, pack: File, skip: Set<String>, config: InstanceSettings, cancelledByUser: () -> Boolean) = flow {
            val created = w.instances.create(plan.name, plan.minecraftVersion, plan.loader, plan.loaderVersion, "mrpack:test")
            emit(ModpackInstallProgress(InstallProgress("mods", "Downloading mods", 1, 10, 1, 10), created.id))
            emit(ModpackInstallProgress(InstallProgress("mods", "Downloading mods", 1, 10, 1, 10, error = "No connection")))
        }
    }

    private fun games(w: FakeWorld) = runBlocking { w.instances.instances().first() }

    private fun titles() = shadowOf(notifications).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) }

    @Test
    fun aFailedModpackInstallPostsNothingAndRemovesItsGame() {
        val w = world()
        val dir = workDir("Broken pack")
        val before = games(w).map { it.id }
        val result = runBlocking { worker(w, dir, FailingImporter(w)).doWork() }

        assertTrue(result is ListenableWorker.Result.Failure)
        assertEquals(before, games(w).map { it.id })
        assertTrue(titles().toString(), titles().isEmpty())
        assertFalse(dir.exists())
    }

    @Test
    fun aRerunAfterTheProcessDiedRemovesTheGameTheKilledRunLeft() {
        val w = world()
        val dir = workDir("Pack")
        val leftover = runBlocking { w.instances.create("Pack", "1.21.1", Loader.FABRIC, null, "mrpack:pack") }
        File(dir, InstallWork.CREATED_FILE).writeText(leftover.id)
        val before = games(w).size

        val result = runBlocking { worker(w, dir, w.importer).doWork() }

        assertTrue(result is ListenableWorker.Result.Success)
        assertNull(runBlocking { w.instances.get(leftover.id) })
        assertEquals(before, games(w).size)
    }

    @Test
    fun aRerunAfterTheGameFinishedInstallingKeepsItAndMakesNoSecondOne() {
        val w = world()
        val dir = workDir("Pack")
        val done = runBlocking {
            val made = w.instances.create("Pack", "1.21.1", Loader.FABRIC, null, "mrpack:pack")
            made.copy(installed = true).also { w.instances.update(it) }
        }
        File(dir, InstallWork.CREATED_FILE).writeText(done.id)
        val before = games(w).size
        var imported = 0
        val counting = object : ModpackImporter by w.importer {
            override fun install(plan: ModpackPlan, pack: File, skip: Set<String>, config: InstanceSettings, cancelledByUser: () -> Boolean): Flow<ModpackInstallProgress> {
                imported++
                return w.importer.install(plan, pack, skip, config)
            }
        }

        val result = runBlocking { worker(w, dir, counting).doWork() }

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(0, imported)
        assertEquals(done.id, (result as ListenableWorker.Result.Success).outputData.getString("instanceId"))
        assertNotNull(runBlocking { w.instances.get(done.id) })
        assertEquals(before, games(w).size)
    }

    /** Notes whether the instance lock is held each time the install scan lists the mods, and fails the scan as told. */
    private class WatchedMods(private val w: FakeWorld, private val fail: Throwable? = null) : ModInstaller by w.mods {
        val held = mutableListOf<Boolean>()
        var refusedEdit = false

        override suspend fun installed(instance: Instance): List<InstalledMod> {
            held += w.edits.isHeld(instance.id)
            refusedEdit = runCatching { w.edits.edit(instance.id) {} }.exceptionOrNull() is InstanceBusyException
            fail?.let { throw it }
            return w.mods.installed(instance)
        }
    }

    @Test
    fun theChecksAfterAModpackInstallHoldTheInstanceLock() {
        val w = world()
        val mods = WatchedMods(w)
        val result = runBlocking { worker(w, workDir("Pack"), w.importer, mods).doWork() }

        assertTrue(result is ListenableWorker.Result.Success)
        val id = (result as ListenableWorker.Result.Success).outputData.getString("instanceId")!!
        assertTrue(mods.held.isNotEmpty())
        assertTrue(mods.held.all { it })
        assertTrue(mods.refusedEdit)
        assertFalse(w.edits.isHeld(id))
    }

    @Test
    fun aFailedCheckAfterAModpackInstallLetsTheLockGo() {
        val w = world()
        val mods = WatchedMods(w, IllegalStateException("scan broke"))
        val result = runBlocking { worker(w, workDir("Pack"), w.importer, mods).doWork() }

        assertTrue(result is ListenableWorker.Result.Success)
        val id = (result as ListenableWorker.Result.Success).outputData.getString("instanceId")!!
        assertEquals(listOf(true), mods.held)
        assertFalse(w.edits.isHeld(id))
    }

    @Test
    fun aCancelledCheckAfterAModpackInstallLetsTheLockGo() {
        val w = world()
        val mods = WatchedMods(w, kotlinx.coroutines.CancellationException("stopped"))
        val before = games(w).map { it.id }.toSet()
        val thrown = runCatching { runBlocking { worker(w, workDir("Pack"), w.importer, mods).doWork() } }.exceptionOrNull()

        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertEquals(listOf(true), mods.held)
        val made = games(w).map { it.id }.filter { it !in before }
        assertTrue(made.isNotEmpty())
        made.forEach { assertFalse(w.edits.isHeld(it)) }
    }

    @Test
    fun cleanupClearsAStuckInstallNotificationAndTheHalfMadeGame() {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        InstallNotifications.createChannel(context)
        val stuck = NotificationCompat.Builder(context, InstallNotifications.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_download).setContentTitle("Installing the modpack Pack").setOngoing(true).build()
        notifications.notify(42, stuck)
        val work = InstallWork(context, w.paths, w.gate, Dispatchers.IO, { w.edits })
        val halfMade = runBlocking { w.instances.create("Pack", "1.21.1", Loader.FABRIC, null, "mrpack:pack") }
        work.modpackRoot.resolve("run").apply { mkdirs() }.resolve(InstallWork.CREATED_FILE).writeText(halfMade.id)

        runBlocking { InstallCleanup(context, work, w.instances, Dispatchers.IO).clearIfIdle() }

        assertTrue(notifications.activeNotifications.none { it.id == 42 })
        assertNull(runBlocking { w.instances.get(halfMade.id) })
        assertFalse(work.modpackRoot.exists())
    }

    @Test
    fun aDamagedMrpackIsCalledDamaged() {
        assertTrue(IncomingKind.namedMrpack("broken.mrpack", null))
        assertTrue(IncomingKind.namedMrpack("download", IncomingKind.MRPACK_MIME))
        assertFalse(IncomingKind.namedMrpack("pack.zip", "application/zip"))
        assertEquals(IncomingKind.DAMAGED_MODPACK, IncomingKind.of(false, namedMrpack = true, mayBeModpack = true))
        assertEquals(IncomingKind.DAMAGED_MODPACK, IncomingKind.of(false, namedMrpack = false, mayBeModpack = true))
        assertEquals(IncomingKind.UNSUPPORTED, IncomingKind.of(false))
        assertEquals(IncomingKind.MODPACK, IncomingKind.of(true, namedMrpack = true, mayBeModpack = true))
        assertNotNull(context.getString(R.string.incoming_modpack_damaged))
    }

    @Test
    fun startupSweepsStaleScanCacheFoldersAndKeepsFreshOnes() {
        val w = world()
        val scanDir = w.paths.cacheDir.resolve("scan").apply { mkdirs() }
        val staleDir = File(scanDir, "f111").apply { mkdirs() }
        val staleJar = File(staleDir, "old.jar").apply { writeText("old") }
        val freshDir = File(scanDir, "f222").apply { mkdirs() }
        val freshJar = File(freshDir, "new.jar").apply { writeText("new") }
        val oldTime = System.currentTimeMillis() - 2 * 60 * 60 * 1000L
        staleJar.setLastModified(oldTime)
        staleDir.setLastModified(oldTime)

        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, GameFilesChanges(context), Optional.empty(), Provider { error("not used") },
            com.phonelauncher.app.launch.PlayTimeCredits(w.instances, w.sessions), Provider { w.ops },
            CoroutineScope(Dispatchers.IO), Dispatchers.IO,
        )
        startup.start()
        runBlocking { startup.awaitMaintenance() }

        assertFalse(staleDir.exists())
        assertTrue(freshJar.isFile)
    }
}
