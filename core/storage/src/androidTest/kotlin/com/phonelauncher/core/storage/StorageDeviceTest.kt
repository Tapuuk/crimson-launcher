package com.phonelauncher.core.storage

import android.content.Intent
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.storage.db.LauncherDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StorageDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: LauncherDatabase
    private val paths by lazy { LauncherPathsImpl(context, Dispatchers.IO) }
    private val scratch by lazy { File(context.cacheDir, "storage-device-test").apply { mkdirs() } }

    @Before
    fun setUp() {
        context.deleteDatabase(DB_NAME)
        db = Room.databaseBuilder(context, LauncherDatabase::class.java, DB_NAME).build()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(DB_NAME)
        scratch.deleteRecursively()
    }

    @Test
    fun instanceLifecycleOnDisk() = runBlocking {
        paths.ensureCreated()
        assertTrue(paths.runtimesDir.isDirectory && paths.cacheDir.isDirectory)
        val repo = InstanceRepositoryImpl(db.instanceDao(), paths, Dispatchers.IO)
        val created = repo.create("Device test", "1.21.4", Loader.FABRIC, "0.16.9")
        assertTrue(paths.modsDir(created.id).isDirectory)
        assertEquals(File(context.filesDir, "game/instances/${created.id}"), paths.gameDir(created.id))

        val updated = created.copy(installed = true, settings = InstanceSettings(RendererId.ZINK, GraphicsApi.VULKAN, 2048))
        repo.update(updated)
        assertEquals(updated, repo.get(created.id))
        assertEquals(listOf(updated), repo.instances().first())

        File(paths.modsDir(created.id), "sodium.jar").writeText("jar")
        paths.sessionsDir(created.id).mkdirs()
        repo.delete(created.id)
        assertNull(repo.get(created.id))
        assertFalse(paths.gameDir(created.id).exists())
        assertFalse(paths.sessionsDir(created.id).exists())
    }

    @Test
    fun historiesSurviveReopen() = runBlocking {
        val outcome = LaunchOutcome("dev", "1.21.4", Loader.FABRIC, RendererId.MOBILEGLUES, GraphicsApi.OPENGL, true, 3.5, false, 10)
        val fix = FixRecord("r1", "i1", Fix.DisableMods(listOf("a.jar")), 20, mapOf("a.jar" to "a.jar.disabled"), origin = "test")
        LaunchHistoryImpl(db.launchOutcomeDao()).record(outcome)
        FixHistoryImpl(db.fixRecordDao()).save(fix)
        db.close()

        db = Room.databaseBuilder(context, LauncherDatabase::class.java, DB_NAME).build()
        assertEquals(listOf(outcome), LaunchHistoryImpl(db.launchOutcomeDao()).forDevice("dev", "1.21.4", Loader.FABRIC))
        val fixes = FixHistoryImpl(db.fixRecordDao())
        assertEquals(listOf(fix), fixes.forInstance("i1"))
        fixes.markUndone("r1", 30)
        assertEquals(30L, fixes.forInstance("i1").single().undoneAtEpochMs)
    }

    @Test
    fun settingsPersistAcrossInstances() = runBlocking {
        val file = File(scratch, "settings.preferences_pb")
        val first = SettingsRepositoryImpl({ file }, Dispatchers.IO)
        assertEquals(AppSettings(), first.settings.first())
        first.update { it.copy(followSystem = true, keepSessionsMb = 250, firstRunDone = true) }
        assertEquals(AppSettings(followSystem = true, keepSessionsMb = 250, firstRunDone = true), first.settings.first())
        assertTrue(file.length() > 0)
    }

    @Test
    fun aSettingChangedInAnotherProcessShowsUpHere() = runBlocking {
        val file = File(scratch, "shared.preferences_pb").apply { delete() }
        val here = SettingsRepositoryImpl({ file }, Dispatchers.IO)
        assertFalse(here.settings.first().fpsOverlay)
        context.startService(Intent(context, SettingsWriterService::class.java).putExtra(SettingsWriterService.FILE, file.path))
        withTimeout(15_000) { here.settings.first { it.fpsOverlay } }
        Unit
    }

    @Test
    fun deviceProfileRoundTrip() = runBlocking {
        val store = DeviceProfileStoreImpl({ File(scratch, "profile.json") }, Dispatchers.IO)
        val profile = DeviceProfile(
            manufacturer = "Google", model = "sdk_gphone64_arm64", socModel = null, hardware = "ranchu",
            androidSdk = 37, androidRelease = "17", buildFingerprint = "fp", abis = listOf(Abi.ARM64_V8A),
            is64Bit = true, cpuCores = 4, cpuMaxFreqKhz = listOf(null), totalMemBytes = 4L shl 30,
            gpu = null, vulkan = null, thermalHeadroomAvailable = false, scannedAtEpochMs = 1,
        )
        assertNull(store.load())
        store.save(profile)
        assertEquals(profile, store.load())
    }

    private companion object {
        const val DB_NAME = "storage-device-test.db"
    }
}
