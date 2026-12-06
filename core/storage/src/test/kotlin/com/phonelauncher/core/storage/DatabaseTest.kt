package com.phonelauncher.core.storage

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.storage.db.FixRecordEntity
import com.phonelauncher.core.storage.db.LauncherDatabase
import com.phonelauncher.core.storage.db.toEntity
import com.phonelauncher.core.storage.db.toModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DatabaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: LauncherDatabase
    private lateinit var paths: LauncherPathsImpl
    private lateinit var instances: InstanceRepositoryImpl

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LauncherDatabase::class.java).build()
        paths = LauncherPathsImpl({ tmp.root.resolve("files") }, Dispatchers.IO)
        instances = InstanceRepositoryImpl(db.instanceDao(), paths, Dispatchers.IO)
    }

    @After fun tearDown() = db.close()

    private val sampleInstance = Instance(
        id = "abc",
        name = "Fabric 1.21",
        minecraftVersion = "1.21.4",
        loader = Loader.FABRIC,
        loaderVersion = "0.16.9",
        javaMajorVersion = 21,
        installed = true,
        createdAtEpochMs = 1_000,
        lastPlayedEpochMs = 2_000,
        settings = InstanceSettings(RendererId.ZINK, GraphicsApi.VULKAN, 2048, listOf("-Dfoo=bar")),
        modpackSource = "modrinth:xyz",
    )

    @Test
    fun instanceRoundTrip() = runBlocking {
        db.instanceDao().insert(sampleInstance.toEntity())
        assertEquals(sampleInstance, db.instanceDao().get("abc")!!.toModel())
        assertEquals(listOf(sampleInstance), instances.instances().first())

        val renamed = sampleInstance.copy(name = "Renamed", settings = InstanceSettings(), iconFrame = IconFrame.COOKIE_6)
        instances.update(renamed)
        assertEquals(renamed, instances.get("abc"))

        instances.edit("abc") { it.copy(iconFrame = null) }
        assertNull(instances.get("abc")?.iconFrame)
    }

    @Test
    fun updateOfUnknownInstanceFails() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { instances.update(sampleInstance) } }
    }

    @Test
    fun createMakesFolderAndDeleteRemovesIt() = runBlocking {
        val created = instances.create("My world", "1.20.1", Loader.FORGE, "47.3.0")

        assertEquals(36, created.id.length)
        assertEquals(created, instances.get(created.id))
        assertTrue(paths.modsDir(created.id).isDirectory)
        assertEquals(paths.instancesDir.resolve(created.id), paths.gameDir(created.id))
        paths.gameDir(created.id).resolve("options.txt").writeText("x")
        paths.sessionsDir(created.id).apply { mkdirs() }.resolve("log.txt").writeText("y")
        FixHistoryImpl(db.fixRecordDao()).save(FixRecord("f1", created.id, Fix.SafeMode, 5, emptyMap(), origin = "test"))

        instances.delete(created.id)

        assertNull(instances.get(created.id))
        assertFalse(paths.gameDir(created.id).exists())
        assertFalse(paths.sessionsDir(created.id).exists())
        assertTrue(FixHistoryImpl(db.fixRecordDao()).forInstance(created.id).isEmpty())
        assertTrue(instances.instances().first().isEmpty())
    }

    @Test
    fun iconKeyIsAlsoKeptInTheInstanceFolder() = runBlocking {
        val created = instances.create("My world", "1.20.1", Loader.FORGE, "47.3.0")
        assertEquals("default", instances.folderIcon(created.id))

        instances.update(created.copy(icon = "diamond"))

        assertEquals("diamond", instances.folderIcon(created.id))
        assertTrue(paths.gameDir(created.id).resolve("instance.json").readText().contains("\"icon\":\"diamond\""))
    }

    @Test
    fun instancesOrderedByLastPlayed() = runBlocking {
        val a = instances.create("A", "1.21", Loader.VANILLA, null)
        val b = instances.create("B", "1.21", Loader.VANILLA, null)
        instances.update(a.copy(lastPlayedEpochMs = System.currentTimeMillis() + 10_000))
        assertEquals(listOf(a.id, b.id), instances.instances().first().map { it.id })
    }

    @Test
    fun launchHistoryRoundTrip() = runBlocking {
        val history = LaunchHistoryImpl(db.launchOutcomeDao())
        val old = LaunchOutcome("dev1", "1.21.4", Loader.FABRIC, RendererId.MOBILEGLUES, GraphicsApi.OPENGL, true, 12.5, false, 100)
        val new = old.copy(renderer = RendererId.ZINK, graphicsApi = GraphicsApi.VULKAN, crashed = true, firstFrameReached = false, atEpochMs = 200)
        history.record(old)
        history.record(new)
        history.record(old.copy(deviceKey = "dev2"))
        history.record(old.copy(loader = Loader.QUILT))

        assertEquals(listOf(new, old), history.forDevice("dev1", "1.21.4", Loader.FABRIC))
        assertTrue(history.forDevice("dev3", "1.21.4", Loader.FABRIC).isEmpty())
    }

    @Test
    fun fixHistoryRoundTripAndUndo() = runBlocking {
        val history = FixHistoryImpl(db.fixRecordDao())
        val first = FixRecord("r1", "i1", Fix.SetHeap(2048), 10, mapOf("oldHeapMb" to "1024"), origin = "crash_doctor")
        val second = FixRecord("r2", "i1", Fix.DisableMods(listOf("a.jar", "b.jar")), 20, mapOf("a.jar" to "a.jar.disabled"), origin = "compat")
        history.save(first)
        history.save(second)
        history.save(first.copy(id = "r3", instanceId = "i2"))

        assertEquals(listOf(second, first), history.forInstance("i1"))

        history.markUndone("r1", 99)
        assertEquals(99L, history.forInstance("i1").single { it.id == "r1" }.undoneAtEpochMs)
    }

    @Test
    fun unreadableRowsAreSkipped() = runBlocking {
        db.instanceDao().insert(sampleInstance.toEntity())
        db.instanceDao().insert(sampleInstance.copy(id = "bad").toEntity().copy(loader = "FUTURE_LOADER"))
        db.instanceDao().insert(sampleInstance.copy(id = "future-frame").toEntity().copy(iconFrame = "FUTURE_FRAME"))
        assertEquals(listOf("abc", "future-frame"), instances.instances().first().map { it.id })
        assertNull(instances.get("bad"))
        assertNull(instances.get("future-frame")?.iconFrame)

        val fixes = FixHistoryImpl(db.fixRecordDao())
        fixes.save(FixRecord("ok", "i1", Fix.SafeMode, 1, emptyMap(), origin = "t"))
        db.fixRecordDao().upsert(FixRecordEntity("broken", "i1", """{"type":"future_fix"}""", 2, "{}", null, "t"))
        assertEquals(listOf("ok"), fixes.forInstance("i1").map { it.id })
    }

    @Test
    fun launchHistoryKeepsNewestFiftyPerKey() = runBlocking {
        val history = LaunchHistoryImpl(db.launchOutcomeDao())
        val base = LaunchOutcome("dev1", "1.21.4", Loader.FABRIC, RendererId.ZINK, GraphicsApi.VULKAN, true, 1.0, false, 0)
        repeat(60) { history.record(base.copy(atEpochMs = it.toLong())) }
        history.record(base.copy(deviceKey = "dev2"))

        val kept = history.forDevice("dev1", "1.21.4", Loader.FABRIC)
        assertEquals(50, kept.size)
        assertEquals((59 downTo 10).map { it.toLong() }, kept.map { it.atEpochMs })
        assertEquals(51, db.launchOutcomeDao().count())
    }

    @Test
    fun undeletableFolderGoesToTrashAndIsPurgedLater() = runBlocking {
        val created = instances.create("Locked", "1.21", Loader.VANILLA, null)
        val locked = paths.modsDir(created.id).resolve("locked").apply { mkdirs() }
        locked.resolve("a.jar").writeText("x")
        locked.setWritable(false)
        try {
            instances.delete(created.id)
            assertFalse(paths.gameDir(created.id).exists())
            val trashed = paths.trashDir.resolve("${created.id}/game")
            assertTrue(trashed.isDirectory)

            instances.purgeTrash()
            assertTrue(trashed.exists())

            trashed.resolve("mods/locked").setWritable(true)
            instances.purgeTrash()
            assertFalse(trashed.exists())
        } finally {
            locked.setWritable(true)
            paths.trashDir.walkBottomUp().forEach { it.setWritable(true) }
        }
    }

    @Test
    fun invalidInstanceIdIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { paths.gameDir("../escape") }
        assertThrows(IllegalArgumentException::class.java) { paths.sessionsDir("a/b") }
    }

    @Test
    fun playTimeAddsUpAndOtherWritesKeepIt() = runBlocking {
        val created = instances.create("Timed", "1.21.1", Loader.VANILLA, null)
        assertTrue(instances.addPlayTime(created.id, "s1", 90_000))
        assertTrue(instances.addPlayTime(created.id, "s2", 30_000))
        assertTrue(instances.addPlayTime(created.id, "s3", 0))
        assertFalse("a session counts once", instances.addPlayTime(created.id, "s1", 90_000))
        assertEquals(120_000L, instances.get(created.id)!!.playTimeMs)

        // A screen still holding the instance from before the session must not undo it.
        instances.update(created.copy(name = "Renamed"))
        val after = instances.get(created.id)!!
        assertEquals("Renamed", after.name)
        assertEquals(120_000L, after.playTimeMs)
    }

    @Test
    fun version1DatabaseMigratesThroughTwoAndThree() = runBlocking {
        val migrated = openOld(
            1,
            "INSERT INTO instances (id, name, minecraftVersion, loader, installed, createdAtEpochMs, lastPlayedEpochMs, settingsJson) " +
                "VALUES ('old', 'Old', '1.20.1', 'FORGE', 1, 5, 7, '{\"runtimeOverride\":17}')",
        )
        try {
            val row = migrated.instanceDao().get("old")!!.toModel()
            assertEquals("default", row.icon)
            assertEquals(0L, row.playTimeMs)
            assertEquals(7L, row.lastPlayedEpochMs)
            assertEquals(17, row.settings.runtimeOverride)
            assertTrue(migrated.instanceDao().addSessionPlayTime("old", "s1", 60_000))
            assertFalse(migrated.instanceDao().addSessionPlayTime("old", "s1", 60_000))
            assertEquals(60_000L, migrated.instanceDao().get("old")!!.playTimeMs)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun version2DatabaseKeepsIconsAndStartsPlayTimeAtZero() = runBlocking {
        val migrated = openOld(
            2,
            "INSERT INTO instances (id, name, minecraftVersion, loader, installed, createdAtEpochMs, settingsJson, icon) " +
                "VALUES ('old', 'Old', '1.21.1', 'FABRIC', 1, 5, '{}', 'grass')",
        )
        try {
            val row = migrated.instanceDao().get("old")!!.toModel()
            assertEquals("grass", row.icon)
            assertEquals(0L, row.playTimeMs)
            assertTrue(migrated.instanceDao().addSessionPlayTime("old", "s1", 1_000))
            assertEquals(1_000L, migrated.instanceDao().get("old")!!.playTimeMs)
        } finally {
            migrated.close()
        }
    }

    /** The controls layout lives in the settings JSON, so it needs no schema change: v4 rows read and keep it. */
    @Test
    fun version4SettingsWithoutAControlsLayoutReadAsTheDefaultAndKeepOneOnceSet() = runBlocking {
        val migrated = openOld(
            4,
            "INSERT INTO instances (id, name, minecraftVersion, loader, installed, createdAtEpochMs, settingsJson, icon, playTimeMs) " +
                "VALUES ('old', 'Old', '1.21.4', 'VANILLA', 1, 5, '{\"heapMbOverride\":3072}', 'default', 0)",
        )
        try {
            val row = migrated.instanceDao().get("old")!!.toModel()
            assertEquals(null, row.settings.controlsLayout)
            assertEquals(3072, row.settings.heapMbOverride)
            val picked = row.copy(settings = row.settings.copy(controlsLayout = "a1b2c3d4"))
            migrated.instanceDao().update(picked.toEntity())
            assertEquals(picked, migrated.instanceDao().get("old")!!.toModel())
        } finally {
            migrated.close()
        }
    }

    @Test
    fun version5DatabaseMigratesToSixAndPersistsIconFrame() = runBlocking {
        val migrated = openOld(
            5,
            "INSERT INTO instances (id, name, minecraftVersion, loader, installed, createdAtEpochMs, settingsJson, icon, playTimeMs) " +
                "VALUES ('old', 'Old', '1.21.4', 'FABRIC', 1, 5, '{}', 'default', 0)",
        )
        try {
            val row = migrated.instanceDao().get("old")!!.toModel()
            assertNull(row.iconFrame)
            val framed = row.copy(iconFrame = IconFrame.SUNNY)
            migrated.instanceDao().update(framed.toEntity())
            assertEquals(IconFrame.SUNNY, migrated.instanceDao().get("old")!!.toModel().iconFrame)
        } finally {
            migrated.close()
        }
    }

    /** Builds a database exactly as the exported schema [version] describes, with one row, and opens it with Room. */
    private fun openOld(version: Int, insert: String): LauncherDatabase {
        val schema = Json.parseToJsonElement(File("schemas/${LauncherDatabase::class.java.name}/$version.json").readText()).jsonObject["database"]!!.jsonObject
        val file = tmp.root.resolve("v$version.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            schema["entities"]!!.jsonArray.forEach { entity ->
                val table = entity.jsonObject["tableName"]!!.jsonPrimitive.content
                old.execSQL(entity.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity.jsonObject["indices"]?.jsonArray?.forEach { old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
            old.execSQL(insert)
            old.version = version
        }
        return Room.databaseBuilder(RuntimeEnvironment.getApplication(), LauncherDatabase::class.java, file.path).build()
    }
}
