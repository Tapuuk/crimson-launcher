package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Lwjgl3ify
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FakeModRepository
import com.phonelauncher.crashdoctor.testing.FileModInstaller
import com.phonelauncher.crashdoctor.testing.MemoryDeviceStore
import com.phonelauncher.crashdoctor.testing.MemoryFixHistory
import com.phonelauncher.crashdoctor.testing.MemoryInstances
import com.phonelauncher.crashdoctor.testing.TestPaths
import com.phonelauncher.crashdoctor.testing.instance
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FixApplierTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var paths: TestPaths
    private lateinit var instances: MemoryInstances
    private lateinit var history: MemoryFixHistory
    private lateinit var repo: FakeModRepository
    private lateinit var applier: DefaultFixApplier
    private val start = instance().copy(settings = InstanceSettings(rendererOverride = RendererId.ZINK, heapMbOverride = 2048))

    private val newSodium = ModMetadata(ModSource.MODRINTH, projectId = "sodium", name = "Sodium", fileName = "sodium-0.6.jar", sha1 = "aa", downloadUrl = "https://cdn.modrinth.com/x")
    private val fabricApi = ModMetadata(ModSource.MODRINTH, projectId = "fabric-api", name = "Fabric API", fileName = "fabric-api-0.100.jar", sha1 = "bb", downloadUrl = "https://cdn.modrinth.com/y")

    @Before
    fun setUp() {
        paths = TestPaths(tmp.newFolder("root"))
        instances = MemoryInstances(start)
        history = MemoryFixHistory()
        repo = FakeModRepository(versions = mapOf("sodium" to listOf(newSodium), "fabric-api" to listOf(fabricApi)))
        applier = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history,
            ChainAutoSetup(listOf(RendererId.MOBILEGLUES, RendererId.GL4ES, RendererId.ZINK)), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
        mods.mkdirs()
        listOf("sodium-0.5.jar", "iris-1.7.jar", "lithium.jar").forEach { File(mods, it).writeText(it) }
        File(mods, "old-off.jar.disabled").writeText("off")
        File(paths.gameDir(start.id), "options.txt").writeText("version:3955\nrenderDistance:12\nfov:0.0\n")
    }

    private val mods get() = paths.modsDir(start.id)

    /** Every file name and its content, so a round trip can be compared exactly. */
    private fun snapshot(): Map<String, String> =
        paths.gameDir(start.id).walkTopDown().filter { it.isFile }.associate { it.relativeTo(paths.gameDir(start.id)).path to it.readText() }

    private suspend fun roundTrip(fix: Fix, check: (Instance) -> Unit = {}) {
        val beforeFiles = snapshot()
        val beforeInstance = instances.get(start.id)
        val record = applier.apply(start, fix, origin = "crash_doctor:test")
        check(instances.get(start.id)!!)
        if (fix !is Fix.Advice && fix != Fix.ShareSession) {
            assertEquals(record, history.records[record.id])
        }
        val restored = applier.undo(history.records[record.id] ?: record).instance
        assertEquals(beforeInstance, restored)
        assertEquals(beforeInstance, instances.get(start.id))
        assertEquals(beforeFiles, snapshot())
        history.records[record.id]?.let { assertNotNull(it.undoneAtEpochMs) }
    }

    @Test
    fun switchRenderer() = runTest {
        roundTrip(Fix.SwitchRenderer(RendererId.GL4ES)) { assertEquals(RendererId.GL4ES, it.settings.rendererOverride) }
    }

    @Test
    fun switchRendererToNextInChain() = runTest {
        roundTrip(Fix.SwitchRenderer(null)) { assertEquals(RendererId.MOBILEGLUES, it.settings.rendererOverride) }
    }

    @Test
    fun switchGraphicsApiFromUnset() = runTest {
        roundTrip(Fix.SwitchGraphicsApi(GraphicsApi.OPENGL)) { assertEquals(GraphicsApi.OPENGL, it.settings.graphicsApiOverride) }
        assertNull(instances.get(start.id)!!.settings.graphicsApiOverride)
    }

    @Test
    fun setHeap() = runTest {
        roundTrip(Fix.SetHeap(3072)) { assertEquals(3072, it.settings.heapMbOverride) }
        assertEquals(2048, instances.get(start.id)!!.settings.heapMbOverride)
    }

    @Test
    fun setRenderDistance() = runTest {
        roundTrip(Fix.SetRenderDistance(6)) {
            assertTrue(File(paths.gameDir(start.id), "options.txt").readLines().contains("renderDistance:6"))
        }
    }

    @Test
    fun setRenderDistanceWithoutOptionsLine() = runTest {
        File(paths.gameDir(start.id), "options.txt").writeText("version:3955\nfov:0.0\n")
        roundTrip(Fix.SetRenderDistance(6)) {
            assertTrue(File(paths.gameDir(start.id), "options.txt").readLines().contains("renderDistance:6"))
        }
    }

    @Test
    fun switchRuntime() = runTest {
        roundTrip(Fix.SwitchRuntime(25)) {
            assertEquals(25, it.settings.runtimeOverride)
            assertEquals(start.javaMajorVersion, it.javaMajorVersion)
        }
    }

    @Test
    fun disableModsRenamesAndNeverDeletes() = runTest {
        roundTrip(Fix.DisableMods(listOf("iris-1.7.jar", "old-off.jar"))) {
            assertFalse(File(mods, "iris-1.7.jar").exists())
            assertEquals("iris-1.7.jar", File(mods, "iris-1.7.jar.disabled").readText())
            assertTrue(File(mods, "old-off.jar.disabled").exists())
        }
        assertTrue("an already disabled mod stays disabled", File(mods, "old-off.jar.disabled").exists())
    }

    @Test
    fun safeModeDisablesEveryEnabledMod() = runTest {
        roundTrip(Fix.SafeMode) {
            assertEquals(emptyList<String>(), mods.list()!!.filter { it.endsWith(".jar") })
            assertEquals(4, mods.list()!!.count { it.endsWith(".jar.disabled") })
        }
    }

    @Test
    fun installMod() = runTest {
        roundTrip(Fix.InstallMod("fabric-api", "Fabric API")) { assertTrue(File(mods, "fabric-api-0.100.jar").isFile) }
        assertFalse(File(mods, "fabric-api-0.100.jar").exists())
    }

    @Test
    fun installModOverAnExistingFileKeepsItForUndo() = runTest {
        File(mods, "fabric-api-0.100.jar.disabled").writeText("user's own copy")
        roundTrip(Fix.InstallMod("fabric-api", "Fabric API")) {
            assertEquals("fabric-api-0.100.jar", File(mods, "fabric-api-0.100.jar").readText())
            assertFalse(File(mods, "fabric-api-0.100.jar.disabled").exists())
        }
        assertEquals("user's own copy", File(mods, "fabric-api-0.100.jar.disabled").readText())
    }

    @Test
    fun updateMod() = runTest {
        roundTrip(Fix.UpdateMod("sodium-0.5.jar", "sodium")) {
            assertTrue(File(mods, "sodium-0.6.jar").isFile)
            assertTrue(File(mods, "sodium-0.5.jar.disabled").isFile)
            assertFalse(File(mods, "sodium-0.5.jar").exists())
        }
    }

    private fun lwjgl3ifyVersions(): List<ModMetadata> = listOf("3.1.0", "2.1.18", "2.1.17").map { v ->
        ModMetadata(ModSource.MODRINTH, projectId = Lwjgl3ify.MODRINTH_ID, name = "lwjgl3ify", version = v, fileName = "lwjgl3ify-$v.jar", sha1 = "l$v", downloadUrl = "https://cdn.modrinth.com/l")
    }

    private fun withRepo(r: FakeModRepository) {
        repo = r
        applier = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history, ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
    }

    @Test
    fun installingLwjgl3ifyPicksTheNewestVersion() = runTest {
        withRepo(FakeModRepository(versions = mapOf(Lwjgl3ify.MODRINTH_ID to lwjgl3ifyVersions())))
        roundTrip(Lwjgl3ify.fix()) {
            assertTrue(File(mods, "lwjgl3ify-3.1.0.jar").isFile)
            assertFalse(File(mods, "lwjgl3ify-2.1.18.jar").exists())
        }
    }

    @Test
    fun updatingLwjgl3ifyPicksTheNewestVersion() = runTest {
        File(mods, "lwjgl3ify-1.5.7.jar").writeText("old")
        withRepo(FakeModRepository(versions = mapOf(Lwjgl3ify.MODRINTH_ID to lwjgl3ifyVersions())))
        roundTrip(Lwjgl3ify.fix("lwjgl3ify-1.5.7.jar")) {
            assertTrue(File(mods, "lwjgl3ify-3.1.0.jar").isFile)
            assertTrue(File(mods, "lwjgl3ify-1.5.7.jar.disabled").isFile)
        }
    }

    @Test
    fun updateModKeepingItsLoaderLooksOnlyForABuildOfTheJarsOwnLoader() = runTest {
        val sha = com.phonelauncher.crashdoctor.testing.FileModInstaller.sha1(File(mods, "lithium.jar"))
        val newer = newSodium.copy(projectId = "lithium", fileName = "lithium-2.jar", sha1 = "cc")
        repo = FakeModRepository(updates = mapOf(sha to newer.copy(fileName = "lithium-forge.jar")), sameLoaderUpdates = mapOf(sha to newer))
        applier = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history, ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
        roundTrip(Fix.UpdateMod("lithium.jar", null, keepLoader = true)) {
            assertTrue(File(mods, "lithium-2.jar").isFile)
            assertFalse(File(mods, "lithium-forge.jar").exists())
        }
    }

    @Test
    fun updateModKeepingItsLoaderFailsWhenThereIsNoBuildForIt() = runTest {
        val sha = com.phonelauncher.crashdoctor.testing.FileModInstaller.sha1(File(mods, "lithium.jar"))
        repo = FakeModRepository(updates = mapOf(sha to newSodium.copy(projectId = "lithium", fileName = "lithium-forge.jar", sha1 = "cc")))
        applier = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history, ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
        val failed = runCatching { applier.apply(start, Fix.UpdateMod("lithium.jar", null, keepLoader = true), "test") }.exceptionOrNull()
        assertTrue(failed is FixNotApplicableException)
        assertTrue(File(mods, "lithium.jar").isFile)
    }

    @Test
    fun updateModByHashWhenProjectUnknown() = runTest {
        val sha = com.phonelauncher.crashdoctor.testing.FileModInstaller.sha1(File(mods, "lithium.jar"))
        repo = FakeModRepository(updates = mapOf(sha to newSodium.copy(projectId = "lithium", fileName = "lithium-2.jar", sha1 = "cc")))
        applier = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history, ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
        roundTrip(Fix.UpdateMod("lithium.jar", null)) { assertTrue(File(mods, "lithium-2.jar").isFile) }
    }

    @Test
    fun adviceAndShareChangeNothingAndAreNotSaved() = runTest {
        roundTrip(Fix.Advice("close_other_apps", "Close other apps.")) {}
        roundTrip(Fix.ShareSession) {}
        assertTrue(history.records.isEmpty())
    }

    @Test
    fun setRenderDistanceWithoutOptionsFileRemovesTheFileOnUndo() = runTest {
        File(paths.gameDir(start.id), "options.txt").delete()
        roundTrip(Fix.SetRenderDistance(6)) {
            assertEquals(listOf("renderDistance:6"), File(paths.gameDir(start.id), "options.txt").readLines())
        }
        assertFalse(File(paths.gameDir(start.id), "options.txt").exists())
    }

    @Test
    fun undoKeepsOptionsTheGameWroteIntoANewFile() = runTest {
        val options = File(paths.gameDir(start.id), "options.txt")
        options.delete()
        val record = applier.apply(start, Fix.SetRenderDistance(6), "test")
        options.appendText("fov:0.5\n")
        applier.undo(record)
        assertEquals(listOf("fov:0.5"), options.readLines())
    }

    @Test
    fun disableShadersTurnsOffIrisAndOptifine() = runTest {
        val game = paths.gameDir(start.id)
        File(game, "config").mkdirs()
        File(game, "config/iris.properties").writeText("#Iris\nenableShaders=true\nshaderPack=BSL.zip\n")
        File(game, "optionsshaders.txt").writeText("shaderPack=Sildurs.zip\nantialiasingLevel=0\n")
        roundTrip(Fix.DisableShaders) {
            assertTrue(File(game, "config/iris.properties").readLines().contains("enableShaders=false"))
            assertTrue(File(game, "optionsshaders.txt").readLines().contains("shaderPack=OFF"))
            assertTrue("the mod stays installed", File(mods, "iris-1.7.jar").isFile)
        }
    }

    @Test
    fun disableShadersWithShadersAlreadyOffFails() = runTest {
        File(paths.gameDir(start.id), "optionsshaders.txt").writeText("shaderPack=OFF\n")
        val result = runCatching { applier.apply(start, Fix.DisableShaders, "test") }
        assertTrue(result.exceptionOrNull() is FixNotApplicableException)
        assertTrue(history.records.isEmpty())
    }

    @Test
    fun undoLeavesSettingsTheUserChangedSinceAlone() = runTest {
        val heap = applier.apply(start, Fix.SetHeap(4096), "test")
        instances.update(instances.get(start.id)!!.let { it.copy(settings = it.settings.copy(heapMbOverride = 1024)) })
        assertTrue(runCatching { applier.undo(heap) }.exceptionOrNull() is FixNotApplicableException)
        assertEquals(1024, instances.get(start.id)!!.settings.heapMbOverride)
        assertNull(history.records[heap.id]!!.undoneAtEpochMs)

        val distance = applier.apply(start, Fix.SetRenderDistance(6), "test")
        val options = File(paths.gameDir(start.id), "options.txt")
        options.writeText(options.readText().replace("renderDistance:6", "renderDistance:8"))
        assertTrue(runCatching { applier.undo(distance) }.exceptionOrNull() is FixNotApplicableException)
        assertTrue(options.readLines().contains("renderDistance:8"))
    }

    @Test
    fun undoWithAStaleRecordDoesNothingTheSecondTime() = runTest {
        val record = applier.apply(start, Fix.SetHeap(4096), "test")
        applier.undo(record)
        assertEquals(2048, instances.get(start.id)!!.settings.heapMbOverride)
        applier.undo(record)
        assertEquals(2048, instances.get(start.id)!!.settings.heapMbOverride)
    }

    @Test
    fun undoSkipsModsDeletedSinceAndStillFinishes() = runTest {
        val record = applier.apply(start, Fix.DisableMods(listOf("iris-1.7.jar", "lithium.jar")), "test")
        File(mods, "iris-1.7.jar.disabled").delete()
        val result = applier.undo(record)
        assertEquals(listOf("iris-1.7.jar"), result.skipped)
        assertTrue(File(mods, "lithium.jar").isFile)
        assertNotNull(history.records[record.id]!!.undoneAtEpochMs)
    }

    @Test
    fun cancelledApplyStillSavesWhatItChanged() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gated = object : FixHistory by history {
            override suspend fun save(record: FixRecord) {
                gate.await()
                history.save(record)
            }
        }
        val slow = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, gated,
            ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(), { 1_000L }, UnconfinedTestDispatcher(testScheduler),
        )
        val job = launch { slow.apply(start, Fix.SetRenderDistance(6), "test") }
        testScheduler.advanceUntilIdle()
        job.cancel()
        gate.complete(Unit)
        job.join()
        val saved = history.records.values.singleOrNull()
        val options = File(paths.gameDir(start.id), "options.txt").readLines()
        assertNotNull("the change and its record land together", saved)
        assertTrue(options.contains("renderDistance:6"))
    }

    @Test
    fun switchingAgainMovesOnInsteadOfBack() = runTest {
        val second = start.copy(settings = start.settings.copy(rendererOverride = RendererId.GL4ES))
        instances.update(second)
        applier.apply(second, Fix.SwitchRenderer(null), "test")
        assertEquals(RendererId.ZINK, instances.get(start.id)!!.settings.rendererOverride)
    }

    @Test
    fun switchToNextRendererSkipsTheOneInUse() = runTest {
        val unaware = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history,
            ChainAutoSetup(listOf(RendererId.MOBILEGLUES, RendererId.GL4ES), honorOverride = false), MemoryDeviceStore(),
            { 1_000L }, UnconfinedTestDispatcher(),
        )
        val inUse = start.copy(settings = start.settings.copy(rendererOverride = RendererId.GL4ES))
        instances.update(inUse)
        unaware.apply(inUse, Fix.SwitchRenderer(null), "test")
        assertEquals(RendererId.MOBILEGLUES, instances.get(start.id)!!.settings.rendererOverride)
    }

    @Test
    fun installRefusesIdsThatAreNotSlugs() = runTest {
        for (id in listOf("../evil", "a/b", "x".repeat(65), "")) {
            assertTrue(id, runCatching { applier.apply(start, Fix.InstallMod(id, "x"), "test") }.exceptionOrNull() is FixNotApplicableException)
        }
        assertTrue(history.records.isEmpty())
    }

    @Test
    fun oldSurplusAndOrphanBackupsArePruned() = runTest {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        val backups = File(paths.root, "fix-backups")
        fun backup(game: String, id: String) = File(backups, "$game/$id").apply { mkdirs(); File(this, "a.jar").writeText(id) }
        val fresh = (0 until 51).map { i -> FixRecord("r$i", start.id, Fix.SetHeap(1024), now - i * 1000, emptyMap(), origin = "t") }
        val old = FixRecord("old", start.id, Fix.SetHeap(1024), now - 40 * day, emptyMap(), origin = "t")
        (fresh + old).forEach { history.save(it); backup(start.id, it.id) }
        backup(start.id, "no-record")
        backup("deleted-game", "r0")
        val pruner = DefaultFixApplier(
            instances, paths, FileModInstaller(paths), repo, history, ChainAutoSetup(listOf(RendererId.GL4ES)), MemoryDeviceStore(),
            { now }, UnconfinedTestDispatcher(),
        )
        pruner.pruneBackups()
        val left = File(backups, start.id).list()!!.toSet()
        assertEquals((0 until DefaultFixApplier.MAX_BACKUPS_PER_INSTANCE).map { "r$it" }.toSet(), left)
        assertFalse(File(backups, "deleted-game").exists())
    }

    @Test
    fun backupsArePrunedOnEveryApply() = runTest {
        val backups = File(paths.root, "fix-backups/${start.id}")
        repeat(DefaultFixApplier.MAX_BACKUPS_PER_INSTANCE + 3) { i ->
            File(mods, "fabric-api-0.100.jar").writeText("copy $i")
            applier.apply(start, Fix.InstallMod("fabric-api", "Fabric API"), "test")
        }
        assertEquals(DefaultFixApplier.MAX_BACKUPS_PER_INSTANCE, backups.list()!!.size)
    }

    @Test
    fun undoReportsAReplacedModWhoseBackupWasPruned() = runTest {
        File(mods, "fabric-api-0.100.jar").writeText("user's own copy")
        val record = applier.apply(start, Fix.InstallMod("fabric-api", "Fabric API"), "test")
        File(paths.root, "fix-backups/${start.id}").deleteRecursively()
        val result = applier.undo(history.records[record.id]!!)
        assertEquals(listOf("fabric-api-0.100.jar"), result.skipped)
        assertFalse(File(mods, "fabric-api-0.100.jar").exists())
    }

    @Test
    fun deletingAnInstanceDeletesItsBackups() = runTest {
        File(mods, "fabric-api-0.100.jar").writeText("user's own copy")
        applier.apply(start, Fix.InstallMod("fabric-api", "Fabric API"), "test")
        val other = File(paths.root, "fix-backups/other/r1").apply { mkdirs() }
        assertTrue(File(paths.root, "fix-backups/${start.id}").isDirectory)
        val repo = BackupCleaningInstanceRepository(instances, FixBackups(paths, UnconfinedTestDispatcher()))
        repo.delete(start.id)
        assertNull(instances.get(start.id))
        assertFalse(File(paths.root, "fix-backups/${start.id}").exists())
        assertTrue(other.isDirectory)
    }

    @Test
    fun backupsOfAnUnsafeInstanceIdAreNeverTouched() = runTest {
        val outside = File(paths.root, "keep").apply { mkdirs() }
        val backups = FixBackups(paths, UnconfinedTestDispatcher())
        for (id in listOf("..", "../keep", "a/b", "")) {
            assertTrue(id, runCatching { backups.deleteFor(id) }.isFailure)
        }
        assertTrue(outside.isDirectory)
    }

    @Test
    fun undoTwiceIsHarmless() = runTest {
        val record = applier.apply(start, Fix.SetHeap(4096), "test")
        applier.undo(history.records[record.id]!!)
        instances.update(instances.get(start.id)!!.copy(settings = instances.get(start.id)!!.settings.copy(heapMbOverride = 1024)))
        applier.undo(history.records[record.id]!!)
        assertEquals(1024, instances.get(start.id)!!.settings.heapMbOverride)
    }

    private val options get() = File(paths.gameDir(start.id), "options.txt")

    @Test
    fun disableResourcePackKeepsTheOtherPacksAsWritten() = runTest {
        options.writeText(
            "version:3955\nresourcePacks:[\"vanilla\",\"file/Re-covered.zip\",\"file/Bob\\u0027s Pack.zip\",\"fabric\"]\n" +
                "incompatibleResourcePacks:[\"file/Re-covered.zip\"]\nfov:0.0\n",
        )
        roundTrip(Fix.DisableResourcePack("Re-covered.zip")) {
            val text = options.readText()
            assertTrue(text, "resourcePacks:[\"vanilla\",\"file/Bob\\u0027s Pack.zip\",\"fabric\"]\n" in text)
            assertTrue(text, "incompatibleResourcePacks:[]\n" in text)
        }
    }

    @Test
    fun disableResourcePackFindsAPackWhoseNameTheGameEscaped() = runTest {
        options.writeText("resourcePacks:[\"vanilla\",\"file/Bob\\u0027s Pack.zip\"]\n")
        roundTrip(Fix.DisableResourcePack("Bob's Pack.zip")) { assertEquals("resourcePacks:[\"vanilla\"]\n", options.readText()) }
    }

    @Test
    fun disablingAPackThatIsOffFailsWithoutChanges() = runTest {
        val before = snapshot()
        val result = runCatching { applier.apply(start, Fix.DisableResourcePack("Nope.zip"), "test") }
        assertTrue(result.exceptionOrNull() is FixNotApplicableException)
        assertEquals(before, snapshot())
    }

    @Test
    fun resetConfigMovesTheFileAsideAndUndoBeatsTheRegeneratedDefault() = runTest {
        val config = File(paths.gameDir(start.id), "config/sodium-options.json").apply { parentFile.mkdirs(); writeText("{broken") }
        val before = snapshot()
        val record = applier.apply(start, Fix.ResetConfigFile("config/sodium-options.json"), "test")
        assertFalse(config.exists())
        config.writeText("{\"default\":true}")
        applier.undo(history.records[record.id]!!)
        assertEquals(before, snapshot())
    }

    @Test
    fun resetConfigRefusesPathsOutsideTheConfigFolder() = runTest {
        for (path in listOf("options.txt", "config/../options.txt", "/etc/hosts", "config/missing.json")) {
            val result = runCatching { applier.apply(start, Fix.ResetConfigFile(path), "test") }
            assertTrue(path, result.exceptionOrNull() is FixNotApplicableException)
        }
        assertTrue(File(paths.gameDir(start.id), "options.txt").isFile)
    }

    @Test
    fun disableDataPackMovesItOutOfTheWorldAndBack() = runTest {
        val pack = File(paths.gameDir(start.id), "saves/New World/datapacks/AllMobHeads.zip").apply { parentFile.mkdirs(); writeText("zip") }
        roundTrip(Fix.DisableDataPack("AllMobHeads.zip", "New World")) { assertFalse(pack.exists()) }
        assertTrue(pack.isFile)
    }

    @Test
    fun disableDataPackFindsTheOnlyWorldThatHasIt() = runTest {
        File(paths.gameDir(start.id), "saves/Other/datapacks").mkdirs()
        val pack = File(paths.gameDir(start.id), "saves/Mine/datapacks/heads").apply { mkdirs(); File(this, "pack.mcmeta").writeText("{}") }
        roundTrip(Fix.DisableDataPack("heads")) { assertFalse(pack.exists()) }
    }

    @Test
    fun resetGameOptionDropsTheLineAndUndoPutsItBack() = runTest {
        roundTrip(Fix.ResetGameOption("fov")) { assertEquals("version:3955\nrenderDistance:12\n", options.readText()) }
    }

    @Test
    fun disablingMissingModFailsWithoutChanges() = runTest {
        val before = snapshot()
        val result = runCatching { applier.apply(start, Fix.DisableMods(listOf("nope.jar")), "test") }
        assertTrue(result.exceptionOrNull() is FixNotApplicableException)
        assertEquals(before, snapshot())
        assertTrue(history.records.isEmpty())
    }
}
