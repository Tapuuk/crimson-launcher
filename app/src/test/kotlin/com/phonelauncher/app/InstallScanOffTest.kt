package com.phonelauncher.app

import com.phonelauncher.app.domain.InstallScan
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.NewerBuilds
import com.phonelauncher.app.domain.OffStep
import com.phonelauncher.app.domain.UnobtainableMods
import com.phonelauncher.app.domain.WontStart
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class InstallScanOffTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).apply {
        val instance = instance()
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
    }

    private suspend fun FakeWorld.instance(): Instance = instances.get(FakeData.FABRIC_ID)!!

    private suspend fun FakeWorld.add(fileName: String, modId: String, requires: List<String> = emptyList()) {
        val jar = File(paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }, fileName)
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            val depends = requires.joinToString(",") { "\"$it\":\"*\"" }
            zip.write("""{"schemaVersion":1,"id":"$modId","version":"1.0","name":"${modId.replaceFirstChar { it.uppercase() }}","depends":{$depends}}""".toByteArray())
            zip.closeEntry()
        }
        val cached = File(tmp.newFolder(), fileName).apply { writeText("x") }
        mods.install(cached, ModMetadata(ModSource.LOCAL, modId = modId, name = modId, version = "1.0", sha1 = fileName), instance())
    }

    private fun scan(w: FakeWorld, repo: StubModrinth = StubModrinth()): InstallScan {
        val sources = ModSources(listOf(repo))
        return InstallScan(
            w.mods, ModDepsReader(JarModIndex(w.paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.IO), w.paths),
            NewerBuilds(sources, w.mods, w.modIndex), UnobtainableMods(sources), w.phoneSafe,
        )
    }

    private val plan = FakeModpackImporter.samplePlan("pack")

    private suspend fun FakeWorld.enabled(file: String) = mods.installed(instance()).first { it.fileName == file }.enabled

    @Test
    fun aModWhoseDependencyIsNotOnModrinthIsTurnedOffWithItsCascadeAndEachStepIsReported() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        w.add("fixaddon.jar", "fixaddon", requires = listOf("twilightfixes"))
        w.add("fixaddon2.jar", "fixaddon2", requires = listOf("fixaddon"))
        w.add("other.jar", "other")

        val report = scan(w).run(w.instance(), plan, emptySet())

        assertEquals(
            listOf(
                OffStep("twilightfixes", "twilightforest", true),
                OffStep("fixaddon", "twilightfixes", false),
                OffStep("fixaddon2", "fixaddon", false),
            ),
            report.off,
        )
        assertTrue(report.wontStart.isEmpty())
        assertTrue(w.enabled("other.jar"))
        assertTrue(listOf("twilightfixes.jar", "fixaddon.jar", "fixaddon2.jar").none { w.enabled(it) })
    }

    @Test
    fun theTurnedOffModsAreAlreadySeenSoTheNoticeDoesNotRepeatThem() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))

        scan(w).run(w.instance(), plan, emptySet())

        assertTrue(w.phoneSafeStore.forInstance(FakeData.FABRIC_ID).all { it.seen })
    }

    @Test
    fun aDependencyModrinthHasIsLeftForTheLoaderToReport() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        val repo = StubModrinth(projects = mapOf("twilightforest" to modProject("P1", "twilightforest")), builds = mapOf("P1" to 1))

        val report = scan(w, repo).run(w.instance(), plan, emptySet())

        assertTrue(report.off.isEmpty())
        assertTrue(w.enabled("twilightfixes.jar"))
        assertEquals(listOf("twilightforest"), report.wontStart.map { it.needs })
    }

    @Test
    fun aLookupThatFailedTurnsNothingOff() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))

        val report = scan(w, StubModrinth(projectFails = true)).run(w.instance(), plan, emptySet())

        assertTrue(report.off.isEmpty())
        assertTrue(w.enabled("twilightfixes.jar"))
    }

    @Test
    fun aDependencyThePackListedAsNotOnModrinthIsTurnedOffWithoutALookup() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        val listed = plan.copy(notAvailable = listOf("twilightforest-1.20.1.jar"))

        val report = scan(w, StubModrinth(projectFails = true)).run(w.instance(), listed, emptySet())

        assertEquals(listOf(OffStep("twilightfixes", "twilightforest", true)), report.off)
    }

    @Test
    fun aDependencyThePlayerCanDownloadInTheBrowserIsNotTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        val blocked = plan.copy(entries = listOf(ModpackEntry(ModMetadata(ModSource.LOCAL, name = "Twilight Forest"), "mods/twilightforest-1.20.1.jar", blocked = true)))

        val report = scan(w).run(w.instance(), blocked, emptySet())

        assertTrue(report.off.isEmpty())
        assertEquals(listOf(WontStart("twilightfixes", "twilightforest", WontStart.Why.BROWSER_DOWNLOAD)), report.wontStart)
    }
}
