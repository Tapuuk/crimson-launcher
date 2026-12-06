package com.phonelauncher.app

import com.phonelauncher.app.domain.BrowserCheck
import com.phonelauncher.app.domain.BrowserDownloadController
import com.phonelauncher.app.domain.BrowserFile
import com.phonelauncher.app.domain.BrowserFiles
import com.phonelauncher.app.domain.BrowserPhase
import com.phonelauncher.app.domain.BrowserProblem
import com.phonelauncher.app.domain.CaughtDownload
import com.phonelauncher.app.domain.DirectFile
import com.phonelauncher.app.domain.BrowserOutcome
import com.phonelauncher.app.domain.PickedFile
import com.phonelauncher.app.domain.FileCheck
import com.phonelauncher.app.domain.ScanReport
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.net.BrowserFetched
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserDownloadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun md(algorithm: String, bytes: ByteArray) = MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    private fun file(path: String, md5: String? = null, sha1: String? = null, fileName: String? = null) = BrowserFile(
        ModMetadata(ModSource.ATLAUNCHER, name = "JourneyMap", fileName = fileName ?: path.substringAfterLast('/'), md5 = md5, sha1 = sha1, browserUrl = "https://example.com/jm"),
        path, "https://example.com/jm",
    )

    @Test
    fun theFolderAndTypeComeFromThePacksOwnPath() {
        assertEquals(ProjectType.MOD, file("mods/jm.jar").installerType)
        assertEquals(ProjectType.RESOURCEPACK, file("resourcepacks/pack.zip").installerType)
        assertEquals(ProjectType.SHADER, file("shaderpacks/shader.zip").installerType)
        assertNull(file("config/jm.cfg").installerType)
        assertNull(file("mods/1.12.2/dep.jar").installerType)
        assertNull(file("mods/readme.txt").installerType)
        assertEquals("config", file("config/jm.cfg").folder)
        assertEquals("mods/1.12.2", file("mods/1.12.2/dep.jar").folder)
    }

    @Test
    fun aPathOutsideTheGameFolderHasNoTarget() {
        val dir = tmp.newFolder("game")
        assertEquals(File(dir.canonicalFile, "mods/jm.jar"), BrowserFiles.target(dir, file("mods/jm.jar")))
        assertNull(BrowserFiles.target(dir, file("../evil.jar")))
        assertNull(BrowserFiles.target(dir, file("mods/../../evil.jar")))
    }

    @Test
    fun md5AndSha1BothHaveToMatchWhenThePackGivesThem() {
        val bytes = "jar".toByteArray()
        val f = tmp.newFile("a.jar").apply { writeBytes(bytes) }
        assertTrue(BrowserCheck.verify(f, file("mods/a.jar", md5 = md("MD5", bytes)), emptyList()) is FileCheck.Ok)
        assertTrue(BrowserCheck.verify(f, file("mods/a.jar", sha1 = md("SHA-1", bytes)), emptyList()) is FileCheck.Ok)
        assertTrue(BrowserCheck.verify(f, file("mods/a.jar", md5 = md("MD5", bytes).uppercase()), emptyList()) is FileCheck.Ok)
        val bad = BrowserCheck.verify(f, file("mods/a.jar", md5 = "0".repeat(32)), emptyList())
        assertEquals(FileCheck.HashMismatch("MD5", "0".repeat(32), md("MD5", bytes)), bad)
        assertTrue(BrowserCheck.verify(f, file("mods/a.jar", md5 = md("MD5", bytes), sha1 = "1".repeat(40)), emptyList()) is FileCheck.HashMismatch)
    }

    @Test
    fun withoutAHashTheFileNameDecides() {
        val f = tmp.newFile("x.jar").apply { writeText("x") }
        val want = file("mods/journeymap-1.12.2.jar")
        assertTrue(BrowserCheck.verify(f, want, listOf("other.jar", "Journeymap-1.12.2.jar")) is FileCheck.Ok)
        assertTrue(BrowserCheck.verify(f, want, listOf("other.jar")) is FileCheck.NameMismatch)
        assertTrue(BrowserCheck.verify(f, want, emptyList()) is FileCheck.NameMismatch)
    }

    @Test
    fun aDirectFileAddressIsRecognisedByNameOrArchiveType() {
        assertTrue(DirectFile.isDirect("https://cdn.example.com/files/journeymap.jar?x=1", "other.jar"))
        assertTrue(DirectFile.isDirect("https://cdn.example.com/dl/my%20mod.bin", "my mod.bin"))
        assertFalse(DirectFile.isDirect("https://example.com/mods/journeymap/download", "journeymap.jar"))
        assertFalse(DirectFile.isDirect("http://cdn.example.com/files/journeymap.jar", "journeymap.jar"))
    }

    @Test
    fun aSecondSavedCopyCountsAsTheSameName() {
        assertTrue(BrowserCheck.savedCopyOf("journeymap.jar", "journeymap.jar"))
        assertTrue(BrowserCheck.savedCopyOf("JourneyMap (2).jar", "journeymap.jar"))
        assertFalse(BrowserCheck.savedCopyOf("journeymap (1).zip", "journeymap.jar"))
        assertFalse(BrowserCheck.savedCopyOf("other.jar", "journeymap.jar"))
    }

    private val plan = ModpackPlan("Pack", "1", "1.12.2", Loader.FORGE, null, emptyList(), 0)
    private val instance = Instance(id = "i1", name = "Pack", minecraftVersion = "1.12.2", loader = Loader.FORGE, createdAtEpochMs = 0)

    private class Rig(val scope: TestScope, val tmp: TemporaryFolder, val bytes: ByteArray) {
        val installs = mutableListOf<Pair<File, ModMetadata>>()
        val game: File = tmp.newFolder("game")
        val cache: File = tmp.newFolder("cache")
        val offered = mutableListOf("journeymap.jar")
        var fetchFails = false
        var fetchDelay = 0L
        var locked = false
        var busy = false
        val lockedScans = mutableListOf<Boolean>()
    }

    private fun controller(rig: Rig, instance: Instance): BrowserDownloadController {
        val installer = object : ModInstaller {
            override suspend fun fetch(meta: ModMetadata) = error("unused")
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: com.phonelauncher.core.model.CompatVerdict?, enabled: Boolean): InstalledMod {
                rig.installs += cached.copyTo(File(rig.tmp.root, "installed-" + cached.name), true) to meta
                return InstalledMod(meta.fileName ?: cached.name, true, meta.sha1.orEmpty(), cached.length(), meta)
            }
            override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: com.phonelauncher.core.model.DataPackFolder, replacing: String?) = error("unused")
            override suspend fun installed(instance: Instance) = emptyList<InstalledMod>()
            override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) = Unit
            override suspend fun remove(instance: Instance, fileName: String) = Unit
        }
        val paths = object : com.phonelauncher.core.model.LauncherPaths {
            override val root = rig.tmp.root
            override val instancesDir = rig.tmp.root
            override val sessionsDir = rig.tmp.root
            override val runtimesDir = rig.tmp.root
            override val librariesDir = rig.tmp.root
            override val assetsDir = rig.tmp.root
            override val versionsDir = rig.tmp.root
            override val cacheDir = rig.cache
            override fun gameDir(instanceId: String) = rig.game
            override fun modsDir(instanceId: String) = File(rig.game, "mods")
            override fun sessionsDir(instanceId: String) = rig.tmp.root
            override suspend fun ensureCreated() = Unit
        }
        val instances = com.phonelauncher.app.fake.FakeInstanceRepository()
        val real = kotlinx.coroutines.runBlocking { instances.create("Pack", "1.12.2", Loader.FORGE, null) }
        val dispatcher = StandardTestDispatcher(rig.scope.testScheduler)
        return BrowserDownloadController(
            fetch = { _, into, _ ->
                if (rig.fetchFails) throw java.io.IOException("403")
                into.parentFile?.mkdirs()
                into.writeBytes(rig.bytes)
                if (rig.fetchDelay > 0) kotlinx.coroutines.delay(rig.fetchDelay)
                BrowserFetched(into, rig.bytes.size.toLong(), rig.offered.toList())
            },
            installer = installer,
            paths = paths,
            instances = object : com.phonelauncher.core.model.InstanceRepository by instances {
                override suspend fun get(id: String) = real
            },
            rescan = { _, _, _ -> rig.lockedScans += rig.locked; ScanReport(emptyList(), emptyList()) },
            io = dispatcher,
            lock = { _, block ->
                if (rig.busy) throw com.phonelauncher.app.launch.InstanceBusyException(gameRunning = true)
                rig.locked = true
                try { block() } finally { rig.locked = false }
            },
        )
    }

    private fun caught() = CaughtDownload("https://cdn.example.com/journeymap.jar", "UA", "a=b", "https://example.com/jm")

    @Test
    fun aFileThatMatchesIsInstalledAsFromBrowserAndTheRunMovesOn() = runTest {
        val bytes = "real jar".toByteArray()
        val rig = Rig(this, tmp, bytes)
        val c = controller(rig, instance)
        val files = listOf(file("mods/journeymap.jar", md5 = md("MD5", bytes)), file("config/jm.cfg", md5 = md("MD5", bytes)))
        var outcome: com.phonelauncher.app.domain.BrowserOutcome? = null
        c.start(this, "i1", plan, emptySet(), files) { outcome = it }
        c.onCaught(caught())
        advanceUntilIdle()
        assertEquals(1, rig.installs.size)
        assertEquals(ModSource.BROWSER, rig.installs[0].second.source)
        assertEquals(ProjectType.MOD, rig.installs[0].second.projectType)
        assertEquals(md("SHA-1", bytes), rig.installs[0].second.sha1)
        assertEquals(1, c.run.value?.index)
        c.onCaught(caught())
        advanceUntilIdle()
        assertEquals(File(rig.game, "config/jm.cfg").readText(), "real jar")
        assertEquals(setOf("mods/journeymap.jar", "config/jm.cfg"), outcome?.fetched)
        assertNull(c.run.value)
    }

    @Test
    fun aHashMismatchDeletesTheFileAndShowsTheError() = runTest {
        val rig = Rig(this, tmp, "wrong bytes".toByteArray())
        val c = controller(rig, instance)
        val files = listOf(file("mods/journeymap.jar", md5 = "0".repeat(32)))
        c.start(this, "i1", plan, emptySet(), files) {}
        c.onCaught(caught())
        advanceUntilIdle()
        val run = c.run.value!!
        val problem = run.problem as BrowserProblem.Mismatch
        assertEquals("journeymap.jar", problem.fileName)
        assertTrue(problem.detail.contains("0".repeat(32)))
        assertEquals(BrowserPhase.PAGE, run.phase)
        assertTrue(rig.installs.isEmpty())
        assertFalse(File(rig.game, "mods").exists())
        assertTrue(rig.cache.walkTopDown().none { it.isFile })
        c.retry()
        assertNull(c.run.value!!.problem)
    }

    @Test
    fun aNameMismatchWithoutAHashIsRefused() = runTest {
        val rig = Rig(this, tmp, "x".toByteArray()).also { it.offered.clear(); it.offered += "somethingelse.jar" }
        val c = controller(rig, instance)
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/journeymap.jar"))) {}
        c.onCaught(caught())
        advanceUntilIdle()
        assertTrue(c.run.value!!.problem is BrowserProblem.Mismatch)
        assertTrue(rig.installs.isEmpty())
    }

    @Test
    fun skipMovesToTheNextFile() = runTest {
        val rig = Rig(this, tmp, "x".toByteArray())
        val c = controller(rig, instance)
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/a.jar"), file("mods/b.jar"))) {}
        c.skip()
        assertEquals(1, c.run.value?.index)
    }

    private fun picked(name: String?, bytes: ByteArray?) = PickedFile({ name }, { bytes?.inputStream() })

    private fun TestScope.failedFetch(rig: Rig, c: BrowserDownloadController, files: List<BrowserFile>, onFinished: (BrowserOutcome) -> Unit = {}) {
        rig.fetchFails = true
        c.start(this, "i1", plan, emptySet(), files, onFinished)
        c.onCaught(caught())
        advanceUntilIdle()
        assertEquals(BrowserPhase.PICK, c.run.value?.phase)
    }

    @Test
    fun aPickedFileWithTheRightHashIsInstalledAndTheRunEnds() = runTest {
        val bytes = "jar".toByteArray()
        val rig = Rig(this, tmp, bytes)
        val c = controller(rig, instance)
        var outcome: BrowserOutcome? = null
        failedFetch(rig, c, listOf(file("mods/journeymap.jar", sha1 = md("SHA-1", bytes)))) { outcome = it }
        c.onPicked(picked("download.bin", bytes))
        advanceUntilIdle()
        assertEquals(1, rig.installs.size)
        assertEquals(md("SHA-1", bytes), rig.installs[0].second.sha1)
        assertEquals(setOf("mods/journeymap.jar"), outcome?.fetched)
        assertTrue(rig.cache.walkTopDown().none { it.isFile })
    }

    @Test
    fun aPickedSecondCopyIsTakenWhenThePackGivesNoHash() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        failedFetch(rig, c, listOf(file("mods/journeymap.jar")))
        c.onPicked(picked("journeymap (1).jar", rig.bytes))
        advanceUntilIdle()
        assertEquals(1, rig.installs.size)
    }

    @Test
    fun aPickedFileWithTheWrongHashIsRefusedAndAnotherCanBePicked() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        failedFetch(rig, c, listOf(file("mods/journeymap.jar", sha1 = md("SHA-1", "jar".toByteArray()))))
        c.onPicked(picked("journeymap.jar", "other".toByteArray()))
        advanceUntilIdle()
        assertTrue(c.run.value?.problem is BrowserProblem.Mismatch)
        assertEquals(BrowserPhase.PICK, c.run.value?.phase)
        assertTrue(rig.installs.isEmpty())
        assertFalse(File(rig.game, "mods").exists())
        assertTrue(rig.cache.walkTopDown().none { it.isFile })
        c.onPicked(picked("journeymap.jar", rig.bytes))
        advanceUntilIdle()
        assertEquals(1, rig.installs.size)
    }

    @Test
    fun aCancelledPickChangesNothingAndAnUnreadableOneShowsTheError() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        failedFetch(rig, c, listOf(file("mods/journeymap.jar")))
        c.onPicked(null)
        advanceUntilIdle()
        assertEquals(BrowserPhase.PICK, c.run.value?.phase)
        assertNull(c.run.value?.problem)
        c.onPicked(picked("journeymap.jar", null))
        advanceUntilIdle()
        assertTrue(c.run.value?.problem is BrowserProblem.Failed)
        assertEquals(BrowserPhase.PICK, c.run.value?.phase)
        c.onPicked(PickedFile({ "journeymap.jar" }, { throw java.io.FileNotFoundException("gone") }))
        advanceUntilIdle()
        assertEquals("gone", (c.run.value?.problem as BrowserProblem.Failed).message)
        assertTrue(rig.installs.isEmpty())
        assertTrue(rig.cache.walkTopDown().none { it.isFile })
    }

    @Test
    fun aPickIsIgnoredWhileThePageCanStillCatchTheDownload() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/journeymap.jar"))) {}
        c.onPicked(picked("journeymap.jar", rig.bytes))
        advanceUntilIdle()
        assertEquals(BrowserPhase.PAGE, c.run.value?.phase)
        assertTrue(rig.installs.isEmpty())
    }

    @Test
    fun theFinalScanRunsWithTheInstanceLocked() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        var outcome: BrowserOutcome? = null
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/journeymap.jar"))) { outcome = it }
        c.onCaught(caught())
        advanceUntilIdle()
        assertEquals(listOf(true), rig.lockedScans)
        assertFalse(rig.locked)
        assertTrue(outcome?.report != null)
    }

    @Test
    fun theFinalScanIsLeftOutWhileTheGameRuns() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray()).also { it.busy = true }
        val c = controller(rig, instance)
        var outcome: BrowserOutcome? = null
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/journeymap.jar"))) { outcome = it }
        c.onCaught(caught())
        advanceUntilIdle()
        assertTrue(rig.lockedScans.isEmpty())
        assertEquals(setOf("mods/journeymap.jar"), outcome?.fetched)
        assertNull(outcome?.report)
        assertNull(c.run.value)
    }

    @Test
    fun aFailedInstallShowsTheErrorInsteadOfCrashing() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray())
        val c = controller(rig, instance)
        c.start(this, "i1", plan, emptySet(), listOf(file("config/../../escape.cfg", fileName = "escape.cfg"))) {}
        c.onCaught(caught().copy(url = "https://cdn.example.com/escape.cfg"))
        rig.offered.clear(); rig.offered += "escape.cfg"
        advanceUntilIdle()
        assertTrue(c.run.value?.problem is BrowserProblem.Failed)
        assertEquals(BrowserPhase.PAGE, c.run.value?.phase)
    }

    @Test
    fun skipDuringTheFetchStillClearsTheCache() = runTest {
        val rig = Rig(this, tmp, "jar".toByteArray()).also { it.fetchDelay = 1_000 }
        val c = controller(rig, instance)
        c.start(this, "i1", plan, emptySet(), listOf(file("mods/journeymap.jar"), file("mods/b.jar"))) {}
        c.onCaught(caught())
        testScheduler.runCurrent()
        assertTrue(rig.cache.walkTopDown().any { it.isFile })
        c.skip()
        advanceUntilIdle()
        assertTrue(rig.cache.walkTopDown().none { it.isFile })
    }

    @Test
    fun filesOfAPlanAreTheBlockedOnesWithAPageAndNotSkipped() {
        fun entry(path: String, blocked: Boolean, page: String?) = ModpackEntry(
            ModMetadata(ModSource.ATLAUNCHER, name = path, fileName = path.substringAfterLast('/'), browserUrl = page), path, blocked = blocked,
        )
        val p = plan.copy(entries = listOf(
            entry("mods/a.jar", true, "https://x/a"),
            entry("mods/b.jar", true, null),
            entry("mods/c.jar", false, "https://x/c"),
            entry("mods/d.jar", true, "https://x/d"),
        ))
        assertEquals(listOf("mods/a.jar"), BrowserFiles.of(p, setOf("mods/d.jar")).map { it.path })
    }
}

/** A controller that is never started, for tests of the import screen. */
fun idleBrowser(w: FakeWorld) = BrowserDownloadController(
    fetch = { _, _, _ -> error("unused") },
    installer = w.mods,
    paths = w.paths,
    instances = w.instances,
    rescan = { _, _, _ -> ScanReport(emptyList(), emptyList()) },
    io = kotlinx.coroutines.Dispatchers.Unconfined,
    lock = { id, block -> w.edits.install(id, block) },
)
