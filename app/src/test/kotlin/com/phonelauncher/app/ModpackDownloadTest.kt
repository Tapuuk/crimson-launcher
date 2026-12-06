package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeLauncherPaths
import com.phonelauncher.app.incoming.ExternalIntentActivity
import com.phonelauncher.app.ui.browse.ModpackViewModel
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.NoSpaceLeftException
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModpackDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val requests = mutableListOf<DownloadRequest>()
    private var hold: CompletableDeferred<Unit>? = null
    private var diskFull = false

    private val downloader = object : Downloader {
        override suspend fun download(request: DownloadRequest): File = error("unused")
        override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = flow {
            val r = requests.single().also { this@ModpackDownloadTest.requests += it }
            val file = File(r.destPath)
            if (diskFull) throw NoSpaceLeftException(r.destPath)
            file.writeBytes(ByteArray(10))
            emit(DownloadProgress(0, 1, 10, r.sizeBytes, file.name))
            hold?.await()
            emit(DownloadProgress(1, 1, r.sizeBytes ?: 10, r.sizeBytes, null))
        }
    }

    private fun pack(id: String, size: Long?) = ModMetadata(
        ModSource.MODRINTH, projectId = "PACK", versionId = id, name = id, fileName = "$id.mrpack",
        downloadUrl = "https://cdn.modrinth.com/data/PACK/$id.mrpack", sha1 = "a".repeat(40), sizeBytes = size,
        projectType = ProjectType.MODPACK,
    )

    private fun vm(versions: List<ModMetadata>): Pair<ModpackViewModel, File> {
        val repo = object : ModRepository {
            override val source = ModSource.MODRINTH
            override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
            override suspend fun project(projectId: String) =
                ModProject(ModSource.MODRINTH, projectId, "pack", "Pack", "", null, 0, null, emptyList(), emptySet(), emptyList())
            override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
            override suspend fun modpackVersions(projectId: String) = versions
            override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
        }
        val paths = FakeLauncherPaths(tmp.root)
        return ModpackViewModel("PACK", ModSource.MODRINTH, ModSources(listOf(repo)), downloader, paths, dispatcher) to
            File(paths.cacheDir, "incoming")
    }

    @Test
    fun aPackOverTheLimitIsRefusedBeforeAnyDownload() = runTest(dispatcher) {
        val (vm, _) = vm(listOf(pack("big", ExternalIntentActivity.MODPACK_LIMIT + 1)))
        advanceUntilIdle()
        vm.install("big")
        advanceUntilIdle()
        assertTrue(vm.state.value.tooLarge)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aPackBiggerThanTheFreeSpaceIsRefusedBeforeAnyDownload() = runTest(dispatcher) {
        val (vm, _) = vm(listOf(pack("v1", 500)))
        advanceUntilIdle()
        vm.freeBytes = { 499 }
        vm.install("v1")
        advanceUntilIdle()
        assertEquals(500L to 499L, vm.state.value.noSpace)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun theDownloadShowsBytesAndHandsOverTheFile() = runTest(dispatcher) {
        val (vm, _) = vm(listOf(pack("v1", 100)))
        advanceUntilIdle()
        hold = CompletableDeferred()
        val ready = async { vm.ready.first() }
        vm.install("v1")
        advanceUntilIdle()
        assertEquals(10L, vm.state.value.doneBytes)
        assertEquals(100L, vm.state.value.totalBytes)

        hold!!.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.downloading)
        assertTrue(File(ready.await()).exists())
        assertEquals("a".repeat(40), requests.single().sha1)
    }

    @Test
    fun cancellingDeletesThePartFile() = runTest(dispatcher) {
        val (vm, incoming) = vm(listOf(pack("v1", 100)))
        advanceUntilIdle()
        hold = CompletableDeferred()
        vm.install("v1")
        advanceUntilIdle()
        assertTrue(incoming.walk().any { it.isFile })

        vm.cancel()
        advanceUntilIdle()
        assertFalse(incoming.walk().any { it.isFile })
        assertNull(vm.state.value.downloading)
    }

    @Test
    fun aDownloadStartedAgainAfterTheAppWasKilledGoesToTheSameFileSoItResumes() = runTest(dispatcher) {
        val (killed, _) = vm(listOf(pack("v1", 100)))
        advanceUntilIdle()
        hold = CompletableDeferred()
        killed.install("v1")
        advanceUntilIdle()

        val (restarted, _) = vm(listOf(pack("v1", 100)))
        advanceUntilIdle()
        restarted.install("v1")
        advanceUntilIdle()
        assertEquals(2, requests.size)
        assertEquals(requests[0].destPath, requests[1].destPath)
    }

    @Test
    fun runningOutOfStorageMidDownloadSaysSo() = runTest(dispatcher) {
        val (vm, incoming) = vm(listOf(pack("v1", 500)))
        advanceUntilIdle()
        vm.freeBytes = { 600 }
        diskFull = true
        vm.install("v1")
        advanceUntilIdle()
        assertEquals(500L to 600L, vm.state.value.noSpace)
        assertFalse(vm.state.value.downloadFailed)
        assertFalse(incoming.walk().any { it.isFile })
    }

    private fun assembling(fail: Boolean = false): Pair<ModpackViewModel, File> {
        val version = ModMetadata(
            ModSource.ATLAUNCHER, projectId = "Donut", versionId = "1.0.9", name = "1.0.9",
            downloadUrl = "https://download.nodecdn.net/containers/atl/packs/Donut/versions/1.0.9/Configs.json", projectType = ProjectType.MODPACK,
        )
        val repo = object : ModRepository {
            override val source = ModSource.ATLAUNCHER
            override val types = setOf(ProjectType.MODPACK)
            override val assemblesPacks = true
            override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
            override suspend fun project(projectId: String) =
                ModProject(ModSource.ATLAUNCHER, projectId, projectId, "Donut", "", null, 0, null, emptyList(), emptySet(), emptyList())
            override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
            override suspend fun modpackVersions(projectId: String) = listOf(version)
            override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
            override suspend fun packFile(version: ModMetadata, dir: File, progress: suspend (Long, Long?) -> Unit): File {
                File(dir, "parts").mkdirs()
                File(dir, "parts/Configs.zip").writeBytes(ByteArray(5))
                progress(5, 20)
                if (fail) throw java.io.IOException("offline")
                return File(dir, "Donut-1.0.9.zip").apply { writeBytes(ByteArray(20)) }
            }
        }
        val paths = FakeLauncherPaths(tmp.root)
        return ModpackViewModel("Donut", ModSource.ATLAUNCHER, ModSources(listOf(repo)), downloader, paths, dispatcher) to
            File(paths.cacheDir, "incoming")
    }

    @Test
    fun aSiteWithoutOnePackFileBuildsItWithoutAHashAndHandsItOver() = runTest(dispatcher) {
        val (vm, incoming) = assembling()
        advanceUntilIdle()
        val ready = async { vm.ready.first() }
        vm.install("1.0.9")
        advanceUntilIdle()
        val file = File(ready.await())
        assertEquals("Donut-1.0.9.zip", file.name)
        assertEquals(File(incoming, "pack-atlauncher-donut-1.0.9"), file.parentFile)
        assertTrue("the site's own download is skipped", requests.isEmpty())
        assertFalse(vm.state.value.downloadFailed)
    }

    @Test
    fun aFailedPackBuildLeavesNothingBehind() = runTest(dispatcher) {
        val (vm, incoming) = assembling(fail = true)
        advanceUntilIdle()
        vm.install("1.0.9")
        advanceUntilIdle()
        assertTrue(vm.state.value.downloadFailed)
        assertNull(vm.state.value.downloading)
        assertFalse(incoming.walk().any { it.isFile })
    }

    @Test
    fun modpackOnlySitesAreOfferedForModpacksOnly() {
        val site = { source: ModSource, packsOnly: Boolean ->
            object : ModRepository {
                override val source = source
                override val types = if (packsOnly) setOf(ProjectType.MODPACK) else ProjectType.entries.toSet()
                override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
                override suspend fun project(projectId: String) = error("unused")
                override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
                override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
            }
        }
        val sources = ModSources(listOf(site(ModSource.MODRINTH, false), site(ModSource.ATLAUNCHER, true), site(ModSource.TECHNIC, true)))
        assertEquals(listOf(ModSource.MODRINTH), sources.sources)
        assertEquals(listOf(ModSource.MODRINTH), sources.sourcesFor(ProjectType.SHADER))
        assertEquals(listOf(ModSource.MODRINTH, ModSource.ATLAUNCHER, ModSource.TECHNIC), sources.packSources)
    }
}
