package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.content.ContentPagesViewModel
import com.phonelauncher.app.ui.instance.packs.LoaderOffer
import com.phonelauncher.app.ui.instance.packs.PacksEvent
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.app.ui.instance.packs.ShaderLoader
import com.phonelauncher.app.ui.instance.packs.offerLabel
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.content.mods.DefaultModInstaller
import kotlinx.coroutines.CompletableDeferred
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.phonelauncher.core.model.Level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PacksPageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private class PickedFiles(private val from: File) : LocalFiles {
        override fun displayName(uri: String) = uri
        override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File =
            File(from, uri).copyTo(File(dir.apply { mkdirs() }, uri), overwrite = true)
        override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = error("not used")
    }

    // Downloads run on the test's own scope: advanceUntilIdle doesn't wait for background work alone.
    private fun TestScope.packs(
        w: FakeWorld,
        kind: ContentKind,
        picked: File = tmp.root,
        installer: ModInstaller = w.mods,
        repo: ModRepository = w.modRepo,
    ) = PacksViewModel(
        FakeData.FABRIC_ID, kind, w.instances, installer, w.paths, PickedFiles(picked), w.edits, w.modIndex,
        ModSources(listOf(repo)), ModLocks(w.paths, w.io), w.contexts, w.downloads(ModSources(listOf(repo)), on = this), w.io,
    )

    private val FakeWorld.game get() = paths.gameDir(FakeData.FABRIC_ID)

    private fun pack(dir: File, name: String, format: Int, description: String = name) {
        dir.mkdirs()
        ZipOutputStream(File(dir, name).outputStream()).use { z ->
            z.putNextEntry(ZipEntry("pack.mcmeta"))
            z.write("""{"pack":{"pack_format":$format,"description":"$description"}}""".toByteArray())
            z.closeEntry()
        }
    }

    @Test
    fun resourcePacksFollowTheGamesOrderAndTurningOneOnPutsItOnTop() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        pack(dir, "A.zip", 46, "Pack A")
        pack(dir, "B.zip", 34)
        pack(dir, "C.zip", 46)
        File(w.game, "options.txt").writeText("version:4189\nresourcePacks:[\"vanilla\",\"file/A.zip\",\"file/C.zip\"]\nincompatibleResourcePacks:[]\n")
        val vm = packs(w, ContentKind.RESOURCE_PACKS)
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(46, s.gameFormat)
        assertEquals(listOf("C.zip" to true, "A.zip" to true, "B.zip" to false), s.packs.map { it.pack.fileName to it.pack.enabled })
        assertEquals("Pack A", s.packs[1].item().version)
        assertEquals(Level.RISKY, s.packs.single { it.pack.fileName == "B.zip" }.item().warning)
        assertNull(s.packs.single { it.pack.fileName == "A.zip" }.item().warning)

        vm.setEnabled("B.zip", true)
        advanceUntilIdle()
        assertEquals(
            "version:4189\nresourcePacks:[\"vanilla\",\"file/A.zip\",\"file/C.zip\",\"file/B.zip\"]\nincompatibleResourcePacks:[\"file/B.zip\"]\n",
            File(w.game, "options.txt").readText(),
        )
        assertEquals(listOf("B.zip", "C.zip", "A.zip"), vm.state.value.order)

        vm.move("A.zip", up = true)
        advanceUntilIdle()
        assertEquals(listOf("B.zip", "A.zip", "C.zip"), vm.state.value.order)

        vm.setEnabled("C.zip", false)
        advanceUntilIdle()
        assertEquals(
            "version:4189\nresourcePacks:[\"vanilla\",\"file/A.zip\",\"file/B.zip\"]\nincompatibleResourcePacks:[\"file/B.zip\"]\n",
            File(w.game, "options.txt").readText(),
        )
        assertTrue(File(dir, "C.zip").isFile)
    }

    @Test
    fun aPackTheGameNeverListedIsOffAndTurningItOnWritesTheList() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        pack(dir, "A.zip", 46)
        pack(dir, "Old.zip.disabled", 46)
        val vm = packs(w, ContentKind.RESOURCE_PACKS)
        advanceUntilIdle()
        assertTrue(vm.state.value.packs.none { it.pack.enabled })

        vm.setEnabled("Old.zip", true)
        advanceUntilIdle()
        assertTrue(File(dir, "Old.zip").isFile)
        assertEquals("resourcePacks:[\"vanilla\",\"file/Old.zip\"]\n", File(w.game, "options.txt").readText())
        assertEquals(listOf("Old.zip"), vm.state.value.order)
    }

    @Test
    fun nothingIsWrittenWhileTheGameRuns() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        pack(dir, "A.zip", 46)
        val options = "resourcePacks:[\"vanilla\",\"file/A.zip\"]\n"
        File(w.game, "options.txt").writeText(options)
        val vm = packs(w, ContentKind.RESOURCE_PACKS)
        advanceUntilIdle()
        w.gameProcessAlive = true

        vm.setEnabled("A.zip", false)
        advanceUntilIdle()
        assertEquals(PacksEvent.Busy(gameRunning = true), vm.events.first())
        assertEquals(options, File(w.game, "options.txt").readText())
        assertTrue(vm.state.value.packs.single().pack.enabled)

        val shaders = packs(w, ContentKind.SHADER_PACKS)
        pack(File(w.game, "shaderpacks"), "BSL.zip", 0)
        shaders.refresh()
        advanceUntilIdle()
        shaders.setEnabled("BSL.zip", true)
        advanceUntilIdle()
        assertEquals(PacksEvent.Busy(gameRunning = true), shaders.events.first())
        assertTrue(File(w.game, "shaderpacks/BSL.zip").isFile)
        assertFalse(File(w.game, "config/iris.properties").exists())
        assertFalse(shaders.state.value.packs.single().pack.enabled)
    }

    @Test
    fun aPackIsNotRemovedWhileTheGameRuns() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        pack(dir, "A.zip", 46)
        val vm = packs(w, ContentKind.RESOURCE_PACKS)
        advanceUntilIdle()
        w.gameProcessAlive = true

        vm.remove(listOf("A.zip"))
        advanceUntilIdle()
        assertEquals(PacksEvent.Busy(gameRunning = true), vm.events.first())
        assertTrue(File(dir, "A.zip").isFile)
        assertTrue(vm.state.value.removing.isEmpty())
    }

    @Test
    fun aPackBeingUpdatedCantBeRemovedUntilTheUpdateIsDone() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        pack(dir, "A-1.zip", 15)
        val old = File(dir, "A-1.zip")
        val next = ModMetadata(ModSource.MODRINTH, projectId = "a", versionId = "a-2", name = "A-2.zip", fileName = "A-2.zip", version = "2", projectType = ProjectType.RESOURCEPACK)
        val sha1 = DefaultModInstaller.sha1(old)
        val site = object : ModRepository by w.modRepo {
            override suspend fun updates(sha1s: List<String>, instance: Instance, type: ProjectType) = if (sha1 in sha1s) mapOf(sha1 to next) else emptyMap()
        }
        val download = CompletableDeferred<Unit>()
        val slow = object : ModInstaller by w.mods {
            override suspend fun fetch(meta: ModMetadata): File {
                download.await()
                return File(tmp.root, "fetched.zip").also { old.copyTo(it, overwrite = true) }
            }

            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
                val placed = cached.copyTo(File(dir, meta.fileName!!), overwrite = true)
                cached.delete()
                return InstalledMod(placed.name, enabled, DefaultModInstaller.sha1(placed), placed.length(), meta)
            }
        }
        val vm = packs(w, ContentKind.RESOURCE_PACKS, installer = slow, repo = site)
        advanceUntilIdle()
        vm.checkForUpdates()
        advanceUntilIdle()
        assertEquals(setOf("A-1.zip"), vm.state.value.updates.keys)

        vm.updateAll()
        advanceUntilIdle()
        assertTrue(vm.state.value.busy)
        vm.remove(listOf("A-1.zip"))
        advanceUntilIdle()
        assertTrue(vm.state.value.removing.isEmpty())
        assertTrue(old.isFile)

        download.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.busy)
        assertFalse(old.exists())
        assertTrue(File(dir, "A-2.zip").isFile)
    }

    @Test
    fun enablingAShaderPackSetsItInIrisConfigAndSwapsOutTheLast() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "shaderpacks")
        pack(dir, "BSL.zip", 0)
        pack(dir, "Complementary.zip", 0)
        val config = File(w.game, "config/iris.properties").apply { parentFile!!.mkdirs() }
        config.writeText("colorSpace=SRGB\nmaxShadowRenderDistance=32\n")
        val vm = packs(w, ContentKind.SHADER_PACKS)
        advanceUntilIdle()
        assertTrue("downloaded packs Iris doesn't run show off", vm.state.value.packs.none { it.pack.enabled })

        vm.setEnabled("BSL.zip", true)
        advanceUntilIdle()
        assertEquals("BSL.zip", iris(w).getProperty("shaderPack"))
        assertEquals("true", iris(w).getProperty("enableShaders"))
        assertEquals("32", iris(w).getProperty("maxShadowRenderDistance"))
        assertEquals(listOf("BSL.zip"), vm.state.value.packs.filter { it.pack.enabled }.map { it.pack.fileName })

        vm.setEnabled("Complementary.zip", true)
        advanceUntilIdle()
        assertEquals("Complementary.zip", iris(w).getProperty("shaderPack"))
        assertEquals(listOf("Complementary.zip"), vm.state.value.packs.filter { it.pack.enabled }.map { it.pack.fileName })
        assertTrue("files stay as they are", File(dir, "BSL.zip").isFile)

        vm.setEnabled("BSL.zip", false)
        advanceUntilIdle()
        assertEquals("disabling a pack Iris doesn't run changes nothing", "true", iris(w).getProperty("enableShaders"))

        vm.setEnabled("Complementary.zip", false)
        advanceUntilIdle()
        assertEquals("false", iris(w).getProperty("enableShaders"))
        assertTrue(vm.state.value.packs.none { it.pack.enabled })
        assertTrue(File(dir, "Complementary.zip").isFile)
    }

    @Test
    fun theShaderPageShowsThePackIrisRunsAndRenamesADisabledOneBack() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "shaderpacks")
        pack(dir, "BSL.zip", 0)
        pack(dir, "Old.zip", 0)
        File(dir, "Old.zip").renameTo(File(dir, "Old.zip.disabled"))
        File(w.game, "config").mkdirs()
        File(w.game, "config/iris.properties").writeText("shaderPack=BSL.zip\nenableShaders=true\n")
        val vm = packs(w, ContentKind.SHADER_PACKS)
        advanceUntilIdle()
        assertEquals(listOf("BSL.zip"), vm.state.value.packs.filter { it.pack.enabled }.map { it.pack.fileName })

        vm.setEnabled("Old.zip", true)
        advanceUntilIdle()
        assertTrue(File(dir, "Old.zip").isFile)
        assertEquals("Old.zip", iris(w).getProperty("shaderPack"))
        assertEquals(listOf("Old.zip"), vm.state.value.packs.filter { it.pack.enabled }.map { it.pack.fileName })
    }

    @Test
    fun aModpacksYosbrDefaultsShowTheirPacksInOrderAndAChangeKeepsTheRestOfTheDefaults() = runTest(dispatcher) {
        val w = world()
        val dir = File(w.game, "resourcepacks")
        listOf("SodiumTranslations.zip", "Mod Menu Helper.zip", "Chat Reporting Helper.zip").forEach { pack(dir, it, 34) }
        val defaults = File(w.game, "config/yosbr/options.txt").apply { parentFile!!.mkdirs() }
        defaults.writeText(
            "guiScale:3\nresourcePacks:[\"vanilla\",\"fabric\",\"file/SodiumTranslations.zip\",\"file/Mod Menu Helper.zip\"," +
                "\"file/Chat Reporting Helper.zip\"]\nincompatibleResourcePacks:[\"modernfix\"]\n",
        )
        val vm = packs(w, ContentKind.RESOURCE_PACKS)
        advanceUntilIdle()
        assertEquals(listOf("Chat Reporting Helper.zip", "Mod Menu Helper.zip", "SodiumTranslations.zip"), vm.state.value.order)
        assertTrue(vm.state.value.packs.all { it.pack.enabled })
        assertFalse(File(w.game, "options.txt").exists())

        vm.setEnabled("Mod Menu Helper.zip", false)
        advanceUntilIdle()
        assertEquals(
            "guiScale:3\nresourcePacks:[\"vanilla\",\"fabric\",\"file/SodiumTranslations.zip\",\"file/Chat Reporting Helper.zip\"]\n" +
                "incompatibleResourcePacks:[\"modernfix\"]\n",
            File(w.game, "options.txt").readText(),
        )
        assertEquals(listOf("Chat Reporting Helper.zip", "SodiumTranslations.zip"), vm.state.value.order)
    }

    private fun iris(w: FakeWorld) = java.util.Properties().apply { File(w.game, "config/iris.properties").inputStream().use(::load) }

    @Test
    fun theShaderPageNamesTheLoader() = runTest(dispatcher) {
        val w = world()
        val vm = packs(w, ContentKind.SHADER_PACKS)
        advanceUntilIdle()
        assertEquals(ShaderLoader.IRIS, vm.state.value.shaderLoader)
        assertNull(vm.state.value.offer)
    }

    @Test
    fun addingAShaderPackWithoutALoaderOffersOneAndInstallingItNamesIt() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val iris = w.mods.installed(instance).single { it.metadata?.projectId == "YL57xq9U" }
        w.mods.setEnabled(instance, iris.fileName, false)
        val picked = tmp.newFolder("picked")
        pack(picked, "BSL.zip", 0)
        val vm = packs(w, ContentKind.SHADER_PACKS, picked)
        advanceUntilIdle()
        val offer = vm.state.value.offer as LoaderOffer.Ready
        assertNull(vm.state.value.shaderLoader)
        assertFalse(vm.state.value.hasShaderMod)
        assertEquals(listOf(iris.fileName), offer.items.map { it.turnOn })
        assertFalse(vm.state.value.askLoader)

        vm.addFiles(listOf("BSL.zip"))
        advanceUntilIdle()
        assertEquals(PacksEvent.Added(1), vm.events.first())
        assertTrue(vm.state.value.askLoader)

        vm.installLoader()
        advanceUntilIdle()
        assertFalse(vm.state.value.askLoader)
        assertTrue(w.mods.installed(instance).single { it.fileName == iris.fileName }.enabled)
        assertEquals(ShaderLoader.IRIS, vm.state.value.shaderLoader)
        assertNull(vm.state.value.installing)
        assertNull(vm.state.value.offer)
    }

    @Test
    fun theLoaderOfferSaysWhatItDownloadsAndWhatItOnlyEnables() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val meta = ModMetadata(ModSource.MODRINTH, name = "x")
        fun label(vararg items: RequiredMod) = offerLabel(res, LoaderOffer.Ready(items.toList()))
        assertEquals("Install Iris and Sodium", label(RequiredMod("Iris", meta), RequiredMod("Sodium", meta)))
        assertEquals("Enable Iris", label(RequiredMod("Iris", null, turnOn = "iris.jar")))
        assertEquals("Install Iris and enable Sodium", label(RequiredMod("Iris", meta), RequiredMod("Sodium", null, turnOn = "sodium.jar")))
    }

    @Test
    fun cancellingAnEarlierRefreshLeavesLoadingTrueUntilTheLatestOneFinishes() = runTest(dispatcher) {
        val w = world()
        val releaseFirst = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var calls = 0
        val gatedInstances = object : InstanceRepository by w.instances {
            override suspend fun get(id: String): Instance? {
                when (++calls) {
                    1 -> releaseFirst.await()
                    2 -> releaseSecond.await()
                }
                return w.instances.get(id)
            }
        }
        val vm = PacksViewModel(
            FakeData.FABRIC_ID, ContentKind.SHADER_PACKS, gatedInstances, w.mods, w.paths,
            PickedFiles(tmp.root), w.edits, w.modIndex, ModSources(listOf(w.modRepo)),
            ModLocks(w.paths, w.io), w.contexts, w.downloads(ModSources(listOf(w.modRepo)), on = this), w.io,
        )

        runCurrent()
        assertTrue(vm.state.value.loading)

        vm.refresh()
        runCurrent()
        assertTrue("cancelled refresh must not clear loading while replacement refresh runs", vm.state.value.loading)

        releaseFirst.complete(Unit)
        runCurrent()
        assertTrue("loading must stay true until the active refresh completes", vm.state.value.loading)

        releaseSecond.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun cancellingContentPagesRefreshLeavesLoadingTrueUntilLatestFinishes() = runTest(dispatcher) {
        val w = world()
        val releaseFirst = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var calls = 0
        val gatedInstances = object : InstanceRepository by w.instances {
            override suspend fun get(id: String): Instance? {
                when (++calls) {
                    1 -> releaseFirst.await()
                    2 -> releaseSecond.await()
                }
                return w.instances.get(id)
            }
        }
        val vm = ContentPagesViewModel(FakeData.FABRIC_ID, gatedInstances, w.mods, w.paths, w.io)

        vm.refresh()
        runCurrent()
        assertTrue(vm.state.value.loading)

        vm.refresh()
        runCurrent()
        assertTrue("cancelled ContentPages refresh must not clear loading", vm.state.value.loading)

        releaseFirst.complete(Unit)
        runCurrent()
        assertTrue(vm.state.value.loading)

        releaseSecond.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
    }
}
