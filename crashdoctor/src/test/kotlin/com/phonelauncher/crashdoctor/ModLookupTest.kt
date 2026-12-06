package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FixedModIndex
import com.phonelauncher.crashdoctor.testing.MemoryCompatHistory
import com.phonelauncher.crashdoctor.testing.SessionFolders
import com.phonelauncher.crashdoctor.testing.SimpleHeapPolicy
import com.phonelauncher.crashdoctor.testing.config
import com.phonelauncher.crashdoctor.testing.device
import com.phonelauncher.crashdoctor.testing.MemoryDeviceStore
import com.phonelauncher.crashdoctor.testing.MemoryFixHistory
import com.phonelauncher.crashdoctor.testing.MemoryInstances
import com.phonelauncher.crashdoctor.testing.TestPaths
import com.phonelauncher.crashdoctor.testing.instance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModLookupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val modrinth = RecordedModrinth()
    private lateinit var paths: TestPaths
    private lateinit var installer: RecordedJarInstaller
    private lateinit var lookup: ModLookup
    private val fabric = instance(mc = "1.21.1")

    @Before
    fun setUp() {
        paths = TestPaths(tmp.newFolder("root"))
        installer = RecordedJarInstaller(paths)
        lookup = ModLookup(modrinth.repository, installer, Dispatchers.IO)
    }

    @After fun close() = modrinth.close()

    private suspend fun found(modId: String): ModLookup.Match {
        val m = lookup.find(modId, fabric)
        requireNotNull(m) { "$modId not found" }
        assertTrue(m.cached.isFile)
        assertTrue(modId in JarModIds.read(m.cached))
        return m
    }

    @Test
    fun fabricApi() = runTest {
        val m = found("fabric-api")
        assertEquals("P7dR8mSH", m.project.projectId)
        assertEquals("fabric-api-0.116.18+1.21.1.jar", m.meta.fileName)
        assertEquals(listOf("P7dR8mSH"), installer.fetched)
    }

    @Test
    fun sodium() = runTest {
        val m = found("sodium")
        assertEquals("AANobbMI", m.project.projectId)
        assertEquals("sodium-fabric-0.8.13+mc1.21.1.jar", m.meta.fileName)
        assertEquals(listOf("AANobbMI"), installer.fetched)
    }

    @Test
    fun iris() = runTest {
        val m = found("iris")
        assertEquals("YL57xq9U", m.project.projectId)
        assertEquals("iris-fabric-1.8.14-beta.1+mc1.21.1.jar", m.meta.fileName)
    }

    @Test
    fun clothConfig() = runTest {
        val m = found("cloth-config")
        assertEquals("9s6osm5g", m.project.projectId)
        assertEquals("cloth-config-15.0.140-fabric.jar", m.meta.fileName)
    }

    @Test
    fun anIdOnlyProvidedIsFoundThroughTheJarsProvides() = runTest {
        // Older Fabric mods depend on "fabric"; no project has that slug, but Fabric API's jar provides it.
        val m = found("fabric")
        assertEquals("fabric-api", m.project.slug)
    }

    @Test
    fun fabricApiModuleIdsAreNotFoundBySearch() = runTest {
        assertNull(lookup.find("fabric-networking-api-v1", fabric))
        assertEquals(listOf("fabric-networking-api-v1", "fabric networking api v1"), modrinth.searches)
    }

    @Test
    fun searchIsFilteredByLoaderAndMinecraftVersion() = runTest {
        found("sodium")
        val search = modrinth.requests.first { it.contains("/search?") }
        val facets = ("http://x$search").toHttpUrl().queryParameter("facets")
        assertEquals("""[["project_type:mod"],["versions:1.21.1"],["categories:fabric"]]""", facets)
    }

    @Test
    fun unknownIdWithLookalikeHitsIsNotFoundAndTheRejectedJarIsDeleted() = runTest {
        assertNull(lookup.find("sodium-ultra", fabric))
        assertEquals(listOf("WGGNOhWY"), installer.fetched)
        assertTrue(File(paths.cacheDir, "scan").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun unknownIdWithNoHitsRetriesAsWordsThenGivesUp() = runTest {
        assertNull(lookup.find("notarealmod_qq", fabric))
        assertEquals(listOf("notarealmod_qq", "notarealmod qq"), modrinth.searches)
        assertTrue(installer.fetched.isEmpty())
    }

    @Test
    fun underscoreIdIsSearchedAsWordsButOnlyAcceptedWhenTheJarDeclaresIt() = runTest {
        // Fabric's Cloth Config declares cloth-config and cloth-config2, never Forge's cloth_config.
        assertNull(lookup.find("cloth_config", fabric))
        assertEquals(listOf("cloth_config", "cloth config"), modrinth.searches)
        assertEquals(listOf("9s6osm5g", "f8QTxwTe", "wsGFU1GE"), installer.fetched)
        assertTrue(File(paths.cacheDir, "scan").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun idsThatAreNotSlugsNeverReachTheNetwork() = runTest {
        for (id in listOf("../evil", "a/b", "a b", "x".repeat(65), "", "id?x=1")) {
            assertTrue(id, runCatching { lookup.find(id, fabric) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(modrinth.requests.isEmpty())
    }

    private fun applier(paths: TestPaths, instances: MemoryInstances, history: MemoryFixHistory) = DefaultFixApplier(
        instances, paths, installer, modrinth.repository, history, ChainAutoSetup(listOf(RendererId.MOBILEGLUES)), MemoryDeviceStore(),
        { 1_000L }, Dispatchers.IO,
    )

    @Test
    fun installModFixInstallsTheLookedUpModAndUndoRemovesIt() = runTest {
        val instances = MemoryInstances(fabric)
        val history = MemoryFixHistory()
        val applier = applier(paths, instances, history)
        val mods = paths.modsDir(fabric.id)
        for ((id, file) in listOf(
            "fabric-api" to "fabric-api-0.116.18+1.21.1.jar",
            "sodium" to "sodium-fabric-0.8.13+mc1.21.1.jar",
            "iris" to "iris-fabric-1.8.14-beta.1+mc1.21.1.jar",
            "cloth-config" to "cloth-config-15.0.140-fabric.jar",
        )) {
            val record = applier.apply(fabric, Fix.InstallMod(id, id), "crash_doctor:missing_dependency_fabric")
            assertTrue(id in JarModIds.read(File(mods, file)))
            applier.undo(history.records[record.id]!!)
            assertTrue(mods.list().orEmpty().isEmpty())
        }
    }

    @Test
    fun aliasIsTheFallbackWhenTheLookupFindsNothing() = runTest {
        val instances = MemoryInstances(fabric)
        val applier = applier(paths, instances, MemoryFixHistory())
        applier.apply(fabric, Fix.InstallMod("cloth-config", "cloth_config"), "test")
        assertTrue(File(paths.modsDir(fabric.id), "cloth-config-15.0.140-fabric.jar").isFile)
    }

    @Test
    fun fabricApiModuleFallsBackToTheAliasPattern() = runTest {
        val start = SessionStart(fabric, device(), config(RendererId.MOBILEGLUES), emptyList(), "test")
        val dir = SessionFolders.write(tmp.newFolder("session"), start, ExitInfo(1, null, ExitReason.JAVA_CRASH, 1L))
        File(dir, "latest.log").writeText("\t - Mod 'Bad Mod' (badmod) 1.0 requires any version of fabric-networking-api-v1, which is missing!\n")
        val doctor = DefaultCrashDoctor(
            source = { signaturesFile().inputStream() },
            instances = MemoryInstances(fabric),
            modIndex = FixedModIndex(emptyList()),
            compatHistory = MemoryCompatHistory(),
            heapPolicy = SimpleHeapPolicy(),
            autoSetup = ChainAutoSetup(CHAIN),
            nativeLibs = { emptyMap() },
            io = Dispatchers.IO,
        )
        val fix = doctor.analyze(dir).fixes.filterIsInstance<Fix.InstallMod>().single()
        assertEquals(Fix.InstallMod("fabric-api", "fabric-networking-api-v1"), fix)
        val applier = applier(paths, MemoryInstances(fabric), MemoryFixHistory())
        applier.apply(fabric, fix, "test")
        val jar = File(paths.modsDir(fabric.id), "fabric-api-0.116.18+1.21.1.jar")
        assertTrue("fabric-networking-api-v1" in JarModIds.read(jar))
    }

    @Test
    fun unknownIdWithoutAliasIsNotApplicableAndChangesNothing() = runTest {
        val instances = MemoryInstances(fabric)
        val history = MemoryFixHistory()
        val applier = applier(paths, instances, history)
        val e = runCatching { applier.apply(fabric, Fix.InstallMod("sodium-ultra", "sodium-ultra"), "test") }.exceptionOrNull()
        assertTrue(e.toString(), e is FixNotApplicableException)
        assertTrue(paths.modsDir(fabric.id).list().orEmpty().isEmpty())
        assertTrue(history.records.isEmpty())
    }
}
