package com.phonelauncher.crashdoctor

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.compat.history.CompatDatabase
import com.phonelauncher.compat.history.RoomCompatHistory
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FrameTimeSource
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.storage.FixHistoryImpl
import com.phonelauncher.core.storage.InstanceRepositoryImpl
import com.phonelauncher.core.storage.db.LauncherDatabase
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FakeModRepository
import com.phonelauncher.crashdoctor.testing.MemoryDeviceStore
import com.phonelauncher.crashdoctor.testing.SimpleHeapPolicy
import com.phonelauncher.crashdoctor.testing.TestPaths
import com.phonelauncher.crashdoctor.testing.config
import com.phonelauncher.crashdoctor.testing.device
import com.phonelauncher.diagnostics.AndroidSessionEnvironment
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.diagnostics.SessionRecorder
import com.phonelauncher.diagnostics.SessionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A real session folder from the diagnostics recorder, with a planted mixin crash, analyzed and fixed on the device. */
@RunWith(AndroidJUnit4::class)
class CrashDoctorOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var launcherDb: LauncherDatabase
    private lateinit var compatDb: CompatDatabase

    @Before
    fun setUp() {
        root = File(context.filesDir, "crashdoctor-test-${SystemClock.elapsedRealtimeNanos()}").apply { mkdirs() }
        launcherDb = Room.inMemoryDatabaseBuilder(context, LauncherDatabase::class.java).build()
        compatDb = Room.inMemoryDatabaseBuilder(context, CompatDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        launcherDb.close()
        compatDb.close()
        root.deleteRecursively()
    }

    @Test
    fun recordedCrashIsDiagnosedFixedAndUndone() = runBlocking {
        val io = Dispatchers.IO
        val paths = TestPaths(root).apply { ensureCreated() }
        val instances = InstanceRepositoryImpl(launcherDb.instanceDao(), paths, io)
        val inst = instances.create("Crash test", "1.21.1", Loader.FABRIC, "0.16.10")
        val modsDir = paths.modsDir(inst.id)
        val suspectJar = "sodiumoptionsapi-fabric-1.0.10.jar"
        writeJar(File(modsDir, suspectJar), "sodiumoptionsapi", "Sodium Options API", "mixins.sodiumoptionsapi.json", "toni/sodiumoptionsapi/Api.class")
        writeJar(File(modsDir, "sodium-fabric-0.6.13.jar"), "sodium", "Sodium", "sodium.mixins.json", "net/caffeinemc/mods/sodium/client/Sodium.class")
        val modInstaller = DefaultModInstaller(NoDownloads, paths, ModInfoStore(paths, io), io)
        val installed = modInstaller.installed(inst)

        val recorder = SessionRecorder(paths, AndroidSessionEnvironment(context, paths), SessionRegistry(), io)
        val start = SessionStart(inst, device(), config(RendererId.MOBILEGLUES), installed, "test")
        val session = recorder.start(start)
        val gameDir = paths.gameDir(inst.id)
        File(gameDir, "logs").mkdirs()
        File(gameDir, "logs/latest.log").writeText(
            "[18:52:05] [Render thread/INFO] [minecraft/Minecraft]: Backend library: LWJGL version 3.3.3\n" +
                PLANTED_MIXIN_LINE + "\n" +
                "org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException: @Shadow field dim was not located in the target class net.caffeinemc.mods.sodium.client.gui.widgets.FlatButtonWidget. No refMap loaded.\n",
        )
        session.attach(Handle(gameDir))
        session.event(SessionEvent.RendererInit(System.nanoTime(), System.currentTimeMillis(), RendererId.MOBILEGLUES, "4.0"))
        val exit = ExitInfo(1, null, ExitReason.JAVA_CRASH, System.currentTimeMillis())
        session.close(exit)
        withTimeout(30_000) { session.awaitClosed() }
        val dir = session.dir
        for (name in listOf(SessionFiles.SESSION_JSON, SessionFiles.LATEST_LOG, SessionFiles.EVENTS_JSONL, SessionFiles.LOGCAT_TXT)) {
            assertTrue("$name missing", File(dir, name).isFile)
        }

        val compatHistory = RoomCompatHistory(compatDb.outcomes(), io)
        val autoSetup = ChainAutoSetup(listOf(RendererId.MOBILEGLUES, RendererId.GL4ES, RendererId.ZINK))
        val doctor = DefaultCrashDoctor(
            source = { context.assets.open(CrashDoctorModule.SIGNATURES_ASSET) },
            instances = instances,
            modIndex = JarModIndex(paths, JarScanner { System.nanoTime() }, io),
            compatHistory = compatHistory,
            heapPolicy = SimpleHeapPolicy(),
            autoSetup = autoSetup,
            nativeLibs = JarNativeLibIndex(paths, io),
            io = io,
        )
        val t0 = SystemClock.elapsedRealtime()
        val diagnosis = doctor.analyze(dir)
        val analyzeMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "api=${Build.VERSION.SDK_INT} analyze=${analyzeMs}ms diagnosis=${diagnosis.signatureId} suspect=${diagnosis.suspect} fixes=${diagnosis.fixes}")

        assertEquals("mixin_apply_failure", diagnosis.signatureId)
        assertEquals(suspectJar, diagnosis.suspect?.fileName)
        assertEquals(Confidence.HIGH, diagnosis.suspect?.confidence)
        assertEquals(Fix.DisableMods(listOf(suspectJar)), diagnosis.fixes.first())

        val sha1 = installed.single { it.fileName == suspectJar }.sha1
        val learned = compatHistory.outcomes(device().deviceKey, sha1)
        assertEquals(1, learned.size)
        assertEquals(ModResult.CRASHED, learned.single().result)
        assertEquals(RendererId.MOBILEGLUES, learned.single().renderer)

        val fixHistory = FixHistoryImpl(launcherDb.fixRecordDao())
        val applier = DefaultFixApplier(
            instances, paths, modInstaller, FakeModRepository(), fixHistory, autoSetup, MemoryDeviceStore(),
            { System.currentTimeMillis() }, io,
        )
        val before = snapshot(gameDir)
        val instanceBefore = instances.get(inst.id)

        val record = applier.apply(inst, diagnosis.fixes.first(), origin = "crash_doctor:${diagnosis.signatureId}")
        assertFalse(File(modsDir, suspectJar).exists())
        assertTrue(File(modsDir, "$suspectJar.disabled").isFile)
        assertEquals(listOf(record), fixHistory.forInstance(inst.id))
        assertFalse(modInstaller.installed(inst).single { it.fileName == suspectJar }.enabled)

        val heap = applier.apply(inst, Fix.SetHeap(2048), origin = "test")
        assertEquals(2048, instances.get(inst.id)!!.settings.heapMbOverride)
        applier.undo(fixHistory.forInstance(inst.id).first { it.id == heap.id })

        val restored = applier.undo(fixHistory.forInstance(inst.id).first { it.id == record.id }).instance
        assertEquals(instanceBefore, restored)
        assertEquals(before, snapshot(gameDir))
        assertNotNull(fixHistory.forInstance(inst.id).first { it.id == record.id }.undoneAtEpochMs)
        assertTrue(modInstaller.installed(inst).all { it.enabled })

        val again = doctor.analyze(dir)
        assertEquals(diagnosis.signatureId, again.signatureId)
        assertEquals("learned once per session", 1, compatHistory.outcomes(device().deviceKey, sha1).size)
    }

    private fun snapshot(dir: File): Map<String, Long> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.length() }

    private fun writeJar(file: File, id: String, name: String, mixins: String, classPath: String) {
        file.parentFile!!.mkdirs()
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("fabric.mod.json"))
            z.write("""{"schemaVersion":1,"id":"$id","version":"1.0","name":"$name","mixins":["$mixins"]}""".toByteArray())
            z.putNextEntry(ZipEntry(mixins))
            z.write("""{"package":"${classPath.substringBeforeLast('/').replace('/', '.')}.mixin","mixins":["Thing"]}""".toByteArray())
            z.putNextEntry(ZipEntry(classPath))
            z.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, 61))
            z.closeEntry()
        }
    }

    private class Handle(override val gameDir: File) : GameHandle {
        override val frames = object : FrameTimeSource {
            override val capacity = FrameTimeSource.RING_CAPACITY
            override fun drain(out: LongArray) = 0
            override fun droppedCount() = 0L
        }
        override val state: StateFlow<GameState> = MutableStateFlow(GameState.Running(null))
        override suspend fun awaitExit() = ExitInfo(1, null, ExitReason.JAVA_CRASH, 0)
        override fun stop() = Unit
    }

    private object NoDownloads : Downloader {
        override suspend fun download(request: DownloadRequest): File = throw UnsupportedOperationException("no network in this test")
        override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = emptyFlow()
    }

    private companion object {
        const val TAG = "CrashDoctorOnDevice"

        /** From https://github.com/txnimc/SodiumOptionsAPI/issues/46 (also the mixin_apply_failure fixture). */
        const val PLANTED_MIXIN_LINE = "[186月2026 18:52:07.792] [Render thread/FATAL] [mixin/]: Mixin apply for mod sodiumoptionsapi failed mixins.sodiumoptionsapi.json:sodium.FlatButtonWidgetOffsetMixin from mod sodiumoptionsapi -> net.caffeinemc.mods.sodium.client.gui.widgets.FlatButtonWidget: org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException @Shadow field dim was not located in the target class net.caffeinemc.mods.sodium.client.gui.widgets.FlatButtonWidget. No refMap loaded."
    }
}
