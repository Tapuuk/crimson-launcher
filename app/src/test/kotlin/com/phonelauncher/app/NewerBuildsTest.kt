package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.NewerBuild
import com.phonelauncher.app.domain.NewerBuilds
import com.phonelauncher.app.domain.RangePick
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.compat.index.RangeNeed
import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NewerBuildsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private fun v(number: String) = ModMetadata(ModSource.MODRINTH, projectId = "architectury-api", versionId = number, name = "Architectury API", version = number, fileName = "architectury-$number.jar", downloadUrl = "https://cdn.modrinth.com/$number")

    private fun fabric(vararg versions: String) = RangeNeed("FABRIC", versions.toList())

    /** Newest first, like Modrinth lists them. */
    private val builds = listOf(v("1.32.66+fabric"), v("1.20.0+fabric"), v("1.5.113+fabric"), v("1.4.0+fabric"))

    @Test
    fun theNewestVersionEveryRangeAcceptsIsPicked() {
        assertEquals("1.32.66+fabric", RangePick.newest(builds, listOf(fabric(">=1.5.112")))?.version)
        assertEquals("1.5.113+fabric", RangePick.newest(builds, listOf(fabric(">=1.5.112 <1.20")))?.version)
        assertEquals("1.20.0+fabric", RangePick.newest(builds, listOf(fabric(">=1.5.112"), fabric("<1.30")))?.version)
    }

    @Test
    fun noVersionThatMeetsTheRangeIsNoPick() {
        assertNull(RangePick.newest(builds, listOf(fabric(">=2.0.0"))))
    }

    @Test
    fun aNumberThatLeadsWithTheMinecraftVersionIsJudgedByItsOwnPart() {
        val maven = RangeNeed("MAVEN", listOf("[5.5.0,)"))
        val journeymap = listOf("1.12.2-6.0.10+forge", "1.12.2-5.7.1+forge", "1.12.2-5.4.0+forge").map { v(it) }

        assertEquals("1.12.2-6.0.10+forge", RangePick.newest(journeymap, listOf(maven), "1.12.2")?.version)
        assertNull(RangePick.newest(journeymap, listOf(maven)))
        assertNull(RangePick.newest(journeymap, listOf(RangeNeed("MAVEN", listOf("[7,)"))), "1.12.2"))
    }

    private class Repo(private val versions: List<ModMetadata>, private val slug: String = "architectury-api") : ModRepository {
        override val source = ModSource.MODRINTH
        private val project = ModProject(ModSource.MODRINTH, slug, slug, "Architectury API", "", null, 1, null, emptyList(), emptySet(), emptyList())
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(listOf(project), 0, 1)
        override suspend fun project(projectId: String) = if (projectId == slug) project else error("no such project")
        override suspend fun versions(projectId: String, instance: Instance) = versions
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    private class Installer(private val dir: File, private val failInstall: Boolean = false) : ModInstaller {
        val installed = mutableListOf<ModMetadata>()
        val discarded = mutableListOf<File>()
        private var seq = 0

        override suspend fun fetch(meta: ModMetadata): File {
            val sub = File(dir, "f${++seq}").apply { mkdirs() }
            return File(sub, meta.fileName!!).apply { writeText("jar") }
        }

        override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
            if (failInstall) error("disk full")
            installed += meta
            cached.delete()
            cached.parentFile?.delete()
            return InstalledMod(meta.fileName!!, true, "x", 1, metadata = meta)
        }

        override suspend fun discard(cached: File) {
            discarded += cached
            cached.delete()
            cached.parentFile?.takeIf { it.parentFile == dir }?.delete()
        }

        override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String?) = cached
        override suspend fun installed(instance: Instance) = emptyList<InstalledMod>()
        override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) = Unit
        override suspend fun remove(instance: Instance, fileName: String) = Unit
    }

    private class Index(private val ids: List<String>) : ModIndex {
        override suspend fun index(instance: Instance) = emptyList<ModIndexEntry>()
        override suspend fun reindex(instance: Instance) = emptyList<ModIndexEntry>()
        override suspend fun idsOf(jar: File) = ids
    }

    private suspend fun run(unmet: List<UnmetRequirement>, repo: Repo = Repo(builds), ids: List<String> = listOf("architectury")): Pair<List<NewerBuild>, List<ModMetadata>> {
        val w = FakeWorld(tmp.root, kotlinx.coroutines.CoroutineScope(dispatcher), dispatcher)
        val installer = Installer(tmp.newFolder())
        val added = NewerBuilds(ModSources(listOf(repo)), installer, Index(ids)).install(w.instances.get(FakeData.FABRIC_ID)!!, unmet) { it.removeSuffix(".jar") }
        return added to installer.installed
    }

    @Test
    fun aMissingModWithADeclaredRangeGetsTheNewestBuildThatMeetsIt() = runTest(dispatcher) {
        val (added, installed) = run(listOf(UnmetRequirement("slight-gui.jar", "architectury", listOf(fabric(">=1.5.112")))))
        assertEquals(listOf(NewerBuild("Architectury API", "1.32.66+fabric", listOf("slight-gui"))), added)
        assertEquals(listOf("1.32.66+fabric"), installed.map { it.version })
    }

    @Test
    fun theRangesOfEveryModThatNeedsItAreMetTogether() = runTest(dispatcher) {
        val (added, _) = run(listOf(
            UnmetRequirement("a.jar", "architectury", listOf(fabric(">=1.5.112"))),
            UnmetRequirement("b.jar", "architectury", listOf(fabric("<1.30"))),
        ))
        assertEquals(listOf(NewerBuild("Architectury API", "1.20.0+fabric", listOf("a", "b"))), added)
    }

    @Test
    fun aMissingModWithoutADeclaredRangeIsLeftMissing() = runTest(dispatcher) {
        val (added, installed) = run(listOf(UnmetRequirement("slight-gui.jar", "architectury", listOf(fabric("*"))), UnmetRequirement("b.jar", "architectury")))
        assertEquals(emptyList<NewerBuild>(), added)
        assertEquals(emptyList<ModMetadata>(), installed)
    }

    @Test
    fun aRangeNoBuildMeetsInstallsNothing() = runTest(dispatcher) {
        val (added, installed) = run(listOf(UnmetRequirement("slight-gui.jar", "architectury", listOf(fabric(">=2.0.0")))))
        assertEquals(emptyList<NewerBuild>(), added)
        assertEquals(emptyList<ModMetadata>(), installed)
    }

    @Test
    fun aProjectWhoseJarIsAnotherModIsNotInstalled() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, kotlinx.coroutines.CoroutineScope(dispatcher), dispatcher)
        val scanDir = tmp.newFolder()
        val installer = Installer(scanDir)
        val added = NewerBuilds(ModSources(listOf(Repo(builds))), installer, Index(listOf("something-else")))
            .install(w.instances.get(FakeData.FABRIC_ID)!!, listOf(UnmetRequirement("slight-gui.jar", "architectury", listOf(fabric(">=1.5.112"))))) { it.removeSuffix(".jar") }
        assertEquals(emptyList<NewerBuild>(), added)
        assertEquals(emptyList<ModMetadata>(), installer.installed)
        assertEquals(1, installer.discarded.size)
        assertEquals(emptyList<File>(), scanDir.listFiles()?.toList().orEmpty())
    }

    @Test
    fun aFailedInstallDiscardsTheFetchedJarAndScanSubdir() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, kotlinx.coroutines.CoroutineScope(dispatcher), dispatcher)
        val scanDir = tmp.newFolder()
        val installer = Installer(scanDir, failInstall = true)
        val added = NewerBuilds(ModSources(listOf(Repo(builds))), installer, Index(listOf("architectury")))
            .install(w.instances.get(FakeData.FABRIC_ID)!!, listOf(UnmetRequirement("slight-gui.jar", "architectury", listOf(fabric(">=1.5.112"))))) { it.removeSuffix(".jar") }
        assertEquals(emptyList<NewerBuild>(), added)
        assertEquals(1, installer.discarded.size)
        assertEquals(emptyList<File>(), scanDir.listFiles()?.toList().orEmpty())
    }
}
