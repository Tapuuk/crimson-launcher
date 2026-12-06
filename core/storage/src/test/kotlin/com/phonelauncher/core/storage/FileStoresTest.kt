package com.phonelauncher.core.storage

import androidx.datastore.core.createSingleProcessCoordinator
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.storage.db.StorageJson
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileStoresTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun settingsRepo(file: File = File(tmp.root, "settings.preferences_pb")) =
        SettingsRepositoryImpl({ file }, Dispatchers.IO) { createSingleProcessCoordinator(it.canonicalPath) }

    @Test
    fun settingsStartAtDefaultsAndUpdate() = runBlocking {
        val repo = settingsRepo()
        assertEquals(AppSettings(), repo.settings.first())

        repo.update { it.copy(followSystem = true, keepSessions = 5, activeAccountId = "acc") }
        repo.update { it.copy(fpsOverlay = true) }

        assertEquals(
            AppSettings(followSystem = true, keepSessions = 5, activeAccountId = "acc", fpsOverlay = true),
            repo.settings.first(),
        )
    }

    @Test
    fun savedThemeAndDynamicColorAreDroppedAndFollowSystemStartsOff() {
        val old = """{"theme":"LIGHT","dynamicColor":true,"keepSessions":7}"""
        val read = StorageJson.decodeFromString(AppSettings.serializer(), old)
        assertEquals(false, read.followSystem)
        assertEquals(7, read.keepSessions)
    }

    @Test
    fun corruptSettingsFileFallsBackToDefaults() = runBlocking {
        val file = File(tmp.root, "bad.preferences_pb").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7)) }
        assertEquals(AppSettings(), settingsRepo(file).settings.first())
    }

    @Test
    fun oneBadSettingResetsOnlyItself() = runBlocking {
        val file = File(tmp.root, "settings.preferences_pb")
        val raw = """{"firstRunDone":true,"activeAccountId":"acc","keepSessions":"lots","homeSort":"SIDEWAYS",""" +
            """"newThing":1,"launchDefaults":{"maxHeapMb":2048,"defaultFov":"wide"}}"""
        file.outputStream().use {
            PreferencesFileSerializer.writeTo(mutablePreferencesOf(stringPreferencesKey("app_settings") to raw), it)
        }
        val repo = settingsRepo(file)
        val read = repo.settings.first()
        assertEquals(true, read.firstRunDone)
        assertEquals("acc", read.activeAccountId)
        assertEquals(AppSettings().keepSessions, read.keepSessions)
        assertEquals(AppSettings().homeSort, read.homeSort)
        assertEquals(2048, read.launchDefaults.maxHeapMb)

        repo.update { it.copy(fpsOverlay = true) }
        val after = repo.settings.first()
        assertEquals(true, after.firstRunDone)
        assertEquals("acc", after.activeAccountId)
        assertEquals(2048, after.launchDefaults.maxHeapMb)
        assertEquals(true, after.fpsOverlay)
    }

    private val profile = DeviceProfile(
        manufacturer = "Google",
        model = "Pixel 8",
        socModel = "Tensor G3",
        hardware = "zuma",
        androidSdk = 35,
        androidRelease = "15",
        buildFingerprint = "google/shiba/shiba:15/AP3A/1:user/release-keys",
        abis = listOf(Abi.ARM64_V8A),
        is64Bit = true,
        cpuCores = 9,
        cpuMaxFreqKhz = listOf(1_700_000L, null, 2_370_000L),
        totalMemBytes = 8L shl 30,
        gpu = null,
        vulkan = null,
        thermalHeadroomAvailable = true,
        scannedAtEpochMs = 123,
    )

    @Test
    fun deviceProfileRoundTrip() = runBlocking {
        val file = File(tmp.root, "dir/profile.json")
        val store = DeviceProfileStoreImpl({ file }, Dispatchers.IO)
        assertNull(store.load())
        store.save(profile)
        assertEquals(profile, store.load())
        store.save(profile.copy(model = "Pixel 9"))
        assertEquals("Pixel 9", DeviceProfileStoreImpl({ file }, Dispatchers.IO).load()?.model)
    }

    @Test
    fun unreadableOrOldProfileLoadsAsNull() = runBlocking {
        val file = File(tmp.root, "profile.json")
        val store = DeviceProfileStoreImpl({ file }, Dispatchers.IO)
        file.writeText("{not json")
        assertNull(store.load())
        store.save(profile.copy(schemaVersion = 0))
        assertNull(store.load())
    }

    @Test
    fun pathsLayoutAndEnsureCreated() = runBlocking {
        val files = tmp.newFolder("files")
        val paths = LauncherPathsImpl({ files }, Dispatchers.IO)
        assertEquals(File(files, "game"), paths.root)
        assertEquals(File(files, "game/instances/x/mods"), paths.modsDir("x"))
        assertEquals(File(files, "game/sessions/x"), paths.sessionsDir("x"))
        assertEquals(File(files, "game/runtimes"), paths.runtimesDir)
        val dirs = listOf(paths.instancesDir, paths.sessionsDir, paths.runtimesDir, paths.librariesDir, paths.assetsDir, paths.versionsDir, paths.cacheDir)
        assertTrue(dirs.none { it.exists() })

        paths.ensureCreated()
        assertTrue(dirs.all { it.isDirectory })
    }
}
