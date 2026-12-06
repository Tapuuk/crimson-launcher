package com.phonelauncher.app

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.provider.DocumentsContract
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.mods.ModsActions
import com.phonelauncher.app.ui.instance.mods.ModsRoute
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.app.ui.instance.packs.PacksRoute
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The Mods, Resource packs and Shader packs pages' menu actions. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ContentPageActionsTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val w by lazy { FakeWorld(tmp.root, scope, Dispatchers.IO) }
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @After fun tearDown() = scope.cancel()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true, content = content) }
    }

    private fun waitFor(text: String, substring: Boolean = false) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    private fun menu(entry: String) {
        compose.onNodeWithContentDescription("More options").performClick()
        waitFor(entry)
        tap(entry)
        compose.waitForIdle()
    }

    private fun modsVm() = ModsViewModel(
        FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, Dispatchers.IO), ModSources(listOf(w.modRepo)),
        w.compat, w.contexts, w.paths, w.edits, w.recheck, Dispatchers.IO,
    )

    private fun showMods(vm: ModsViewModel = modsVm()) {
        val importVm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, AndroidLocalFiles(app, Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        show { ModsRoute(vm, importVm, ModsActions({}, {}, { _, _ -> })) }
        waitFor("Iris Shaders")
    }

    private fun packsVm(kind: ContentKind, known: List<ModMetadata> = emptyList(), repo: ModRepository = w.modRepo, base: ModInstaller = w.mods): PacksViewModel {
        val installer = object : ModInstaller by base {
            override suspend fun packs(instance: Instance, type: ProjectType) = known.filter { it.projectType == type }
        }
        return PacksViewModel(
            FakeData.FABRIC_ID, kind, w.instances, installer, w.paths, AndroidLocalFiles(app, Dispatchers.IO), w.edits, w.modIndex,
            ModSources(listOf(repo)), ModLocks(w.paths, Dispatchers.IO), w.contexts, w.downloads(ModSources(listOf(repo))), Dispatchers.IO,
        )
    }

    /** Puts what it fetches into the pack folder of the meta's type, like the real installer. */
    private inner class DiskInstaller(private val bytes: ByteArray) : ModInstaller by w.mods {
        override suspend fun fetch(meta: ModMetadata): File = File(tmp.root, "fetched-${meta.fileName}").apply { writeBytes(bytes) }

        override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
            val folder = ContentKind.entries.first { it.projectType == meta.projectType }.folder
            val dir = File(w.paths.gameDir(instance.id), folder)
            val name = meta.fileName!!
            cached.copyTo(File(dir, if (enabled) name else name + ".disabled"), overwrite = true)
            cached.delete()
            return InstalledMod(name, enabled, DefaultModInstaller.sha1(File(dir, if (enabled) name else name + ".disabled")), bytes.size.toLong(), meta)
        }
    }

    /** Offers [meta] as the update of the file with [sha1]; records the hashes each check asks about. */
    private inner class PackSite(private val sha1: String, private val meta: ModMetadata) : ModRepository by w.modRepo {
        val asked = mutableListOf<Pair<List<String>, ProjectType>>()
        override suspend fun updates(sha1s: List<String>, instance: Instance, type: ProjectType): Map<String, ModMetadata> {
            asked += sha1s to type
            return if (sha1 in sha1s) mapOf(sha1 to meta) else emptyMap()
        }
    }

    private fun zipBytes(text: String): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        java.util.zip.ZipOutputStream(out).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write(text.toByteArray()); z.closeEntry() }
    }.toByteArray()

    private fun pack(kind: ContentKind, fileName: String): File {
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), kind.folder).apply { mkdirs() }
        return File(dir, fileName).apply {
            java.util.zip.ZipOutputStream(outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write("{}".toByteArray()); z.closeEntry() }
        }
    }

    private fun downloaded(fileName: String, type: ProjectType, project: String, version: String = "1.0") = ModMetadata(
        ModSource.MODRINTH, projectId = project, versionId = "v-$project-$version", name = fileName, fileName = fileName, version = version, projectType = type,
    )

    /** Polls [done] while running the main looper, for work that hops to IO and back without touching the UI. */
    private fun waitOnMain(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun openedFolder(): String {
        waitOnMain { shadowOf(app).peekNextStartedActivity() != null }
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(DocumentsContract.Document.MIME_TYPE_DIR, intent.type)
        return DocumentsContract.getDocumentId(intent.data)
    }

    private fun relative(dir: File) = dir.canonicalFile.relativeTo(w.paths.instancesDir.canonicalFile).invariantSeparatorsPath

    @Test fun modsOpenTheirFolder() {
        val dir = w.paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }
        showMods()
        menu("Open folder")
        assertEquals(relative(dir), openedFolder())
    }

    @Test fun modsOpenTheConfigFolder() {
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), "config").apply { mkdirs() }
        showMods()
        menu("Open config folder")
        assertEquals(relative(dir), openedFolder())
    }

    private fun opensItsFolder(kind: ContentKind) {
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), kind.folder).apply { mkdirs() }
        val vm = packsVm(kind)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        compose.waitForIdle()
        menu("Open folder")
        assertEquals(relative(dir), openedFolder())
    }

    @Test fun resourcePacksOpenTheirFolder() = opensItsFolder(ContentKind.RESOURCE_PACKS)

    @Test fun shaderPacksOpenTheirFolder() = opensItsFolder(ContentKind.SHADER_PACKS)

    @Test fun modRowsNameTheirProvider() {
        showMods()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Modrinth", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun packRowsShowWhenTheyLastChanged() {
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), "resourcepacks").apply { mkdirs() }
        File(dir, "Old Pack.zip").apply {
            java.util.zip.ZipOutputStream(outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write("{}".toByteArray()); z.closeEntry() }
            setLastModified(java.util.GregorianCalendar(2024, java.util.Calendar.MARCH, 3, 12, 0).timeInMillis)
        }
        val vm = packsVm(ContentKind.RESOURCE_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Old Pack")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Mar 3, 2024", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aDownloadedPackOpensItsHomepage() {
        pack(ContentKind.SHADER_PACKS, "Complementary.zip")
        val vm = packsVm(ContentKind.SHADER_PACKS, listOf(downloaded("Complementary.zip", ProjectType.SHADER, "HVnmMxH1", "r5.4")))
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("r5.4 · Modrinth", substring = true)
        tap("Complementary")
        waitFor("View homepage")
        tap("View homepage")
        assertEquals("https://modrinth.com/shader/HVnmMxH1", shadowOf(app).nextStartedActivity.dataString)
    }

    @Test fun aPackAddedFromAFileHasNoHomepage() {
        pack(ContentKind.RESOURCE_PACKS, "Mine.zip")
        val vm = packsVm(ContentKind.RESOURCE_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Mine")
        tap("Mine")
        waitFor("Remove")
        assertEquals(0, compose.onAllNodes(hasText("View homepage")).fetchSemanticsNodes().size)
    }

    @Test fun aResourcePackUpdatesInPlaceAndStaysActive() {
        val old = pack(ContentKind.RESOURCE_PACKS, "Faithful-1.zip")
        val options = File(w.paths.gameDir(FakeData.FABRIC_ID), "options.txt").apply { writeText("resourcePacks:[\"vanilla\",\"file/Faithful-1.zip\"]\nlang:en_us\n") }
        val next = downloaded("Faithful-2.zip", ProjectType.RESOURCEPACK, "faithful", "2.0")
        val site = PackSite(DefaultModInstaller.sha1(old), next)
        val vm = packsVm(ContentKind.RESOURCE_PACKS, repo = site, base = DiskInstaller(zipBytes("""{"pack":{"description":"two"}}""")))
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Faithful-1")
        compose.onNodeWithContentDescription("Check for updates").performClick()
        waitFor("1 update")
        assertEquals(listOf(listOf(DefaultModInstaller.sha1(old)) to ProjectType.RESOURCEPACK), site.asked)
        compose.mainClock.autoAdvance = false
        tap("Update all")
        val updated = hasText("Updated 1 pack.")
        repeat(180) {
            if (compose.onAllNodes(updated).fetchSemanticsNodes().isEmpty()) {
                Thread.sleep(10)
                compose.mainClock.advanceTimeByFrame()
            }
        }
        assertEquals("the check's snackbar gives way within 3 s, not after its 4 s", 1, compose.onAllNodes(updated).fetchSemanticsNodes().size)
        compose.mainClock.autoAdvance = true
        assertFalse(old.exists())
        assertTrue(File(old.parentFile, "Faithful-2.zip").isFile)
        assertEquals("resourcePacks:[\"vanilla\",\"file/Faithful-2.zip\"]\nlang:en_us\n", options.readText())
    }

    @Test fun aShaderPackTurnedOffStaysOffThroughAnUpdate() {
        val old = pack(ContentKind.SHADER_PACKS, "Complementary-1.zip")
        old.renameTo(File(old.parentFile, "Complementary-1.zip.disabled"))
        val off = File(old.parentFile, "Complementary-1.zip.disabled")
        val next = downloaded("Complementary-2.zip", ProjectType.SHADER, "HVnmMxH1", "r5.5")
        val site = PackSite(DefaultModInstaller.sha1(off), next)
        val vm = packsVm(ContentKind.SHADER_PACKS, repo = site, base = DiskInstaller(zipBytes("{}")))
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Complementary-1")
        compose.onNodeWithContentDescription("Check for updates").performClick()
        waitFor("1 update")
        assertEquals(ProjectType.SHADER, site.asked.single().second)
        tap("Update all")
        waitFor("Updated 1 pack.")
        assertFalse(off.exists())
        assertTrue(File(old.parentFile, "Complementary-2.zip.disabled").isFile)
        assertFalse(File(old.parentFile, "Complementary-2.zip").exists())
    }

    @Test fun theShaderPackTheLoaderRunsStaysRunningThroughAnUpdate() {
        val old = pack(ContentKind.SHADER_PACKS, "Complementary-1.zip")
        val game = w.paths.gameDir(FakeData.FABRIC_ID)
        val iris = File(game, "config/iris.properties").apply { parentFile!!.mkdirs(); writeText("shaderPack=Complementary-1.zip\nenableShaders=true\nmaxShadowRenderDistance=32\n") }
        val optifine = File(game, "optionsshaders.txt").apply { writeText("shaderPack=Complementary-1.zip\n") }
        val next = downloaded("Complementary-2.zip", ProjectType.SHADER, "HVnmMxH1", "r5.5")
        val site = PackSite(DefaultModInstaller.sha1(old), next)
        val vm = packsVm(ContentKind.SHADER_PACKS, repo = site, base = DiskInstaller(zipBytes("{}")))
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Complementary-1")
        compose.onNodeWithContentDescription("Check for updates").performClick()
        waitFor("1 update")
        tap("Update all")
        waitFor("Updated 1 pack.")
        assertTrue(File(old.parentFile, "Complementary-2.zip").isFile)
        val props = java.util.Properties().apply { iris.inputStream().use(::load) }
        assertEquals("Complementary-2.zip", props.getProperty("shaderPack"))
        assertEquals("true", props.getProperty("enableShaders"))
        assertEquals("32", props.getProperty("maxShadowRenderDistance"))
        assertEquals("Complementary-2.zip", java.util.Properties().apply { optifine.inputStream().use(::load) }.getProperty("shaderPack"))
        assertFalse("Oculus wasn't set, so it gets no file", File(game, "config/oculus.properties").exists())
    }

    @Test fun aPackChangesToAnotherVersionOfItsProject() {
        val old = pack(ContentKind.RESOURCE_PACKS, "Faithful-1.zip")
        val now = downloaded("Faithful-1.zip", ProjectType.RESOURCEPACK, "faithful", "1.0")
        val other = downloaded("Faithful-2.zip", ProjectType.RESOURCEPACK, "faithful", "2.0")
        val asked = mutableListOf<ProjectType>()
        val site = object : ModRepository by w.modRepo {
            override suspend fun versions(projectId: String, instance: Instance, type: ProjectType): List<ModMetadata> {
                asked += type
                return listOf(other, now)
            }
        }
        val vm = packsVm(ContentKind.RESOURCE_PACKS, known = listOf(now), repo = site, base = DiskInstaller(zipBytes("{}")))
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Faithful-1")
        vm.select("Faithful-1.zip")
        menu("Change version")
        waitFor("Installed")
        assertEquals(listOf(ProjectType.RESOURCEPACK), asked)
        tap("2.0")
        waitFor("Faithful-1 is now 2.0")
        assertFalse(old.exists())
        assertTrue(File(old.parentFile, "Faithful-2.zip").isFile)
    }

    @Test fun aLockedPackIsNotLookedUp() {
        val old = pack(ContentKind.RESOURCE_PACKS, "Faithful-1.zip")
        val site = PackSite(DefaultModInstaller.sha1(old), downloaded("Faithful-2.zip", ProjectType.RESOURCEPACK, "faithful", "2.0"))
        val vm = packsVm(ContentKind.RESOURCE_PACKS, repo = site)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Faithful-1")
        vm.setLocked(setOf("Faithful-1.zip"), true)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Updates locked").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Check for updates").performClick()
        waitFor("All packs are up to date")
        assertTrue(site.asked.all { it.first.isEmpty() })
        val expected = setOf(DefaultModInstaller.sha1(old))
        val locks = ModLocks(w.paths, Dispatchers.IO)
        compose.waitUntil(10_000) { kotlinx.coroutines.runBlocking { locks.load(FakeData.FABRIC_ID) } == expected }
        assertEquals(expected, kotlinx.coroutines.runBlocking { locks.load(FakeData.FABRIC_ID) })
    }

    @Test fun dataPacksWithNoWorldChosenHaveNoUpdateCheckOrFolder() {
        val vm = packsVm(ContentKind.DATA_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithContentDescription("Check for updates").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().size)
        assertFalse(File(w.paths.gameDir(FakeData.FABRIC_ID), "datapacks").exists())
    }

    @Test fun selectedPacksAreEnabledAndDisabledSeparately() {
        val on = pack(ContentKind.RESOURCE_PACKS, "Bright.zip")
        val off = pack(ContentKind.RESOURCE_PACKS, "Dark.zip").let { f -> File(f.parentFile, "Dark.zip.disabled").also { f.renameTo(it) } }
        val options = File(w.paths.gameDir(FakeData.FABRIC_ID), "options.txt").apply { writeText("resourcePacks:[\"vanilla\",\"file/Bright.zip\"]\n") }
        val vm = packsVm(ContentKind.RESOURCE_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Dark")
        vm.select("Bright.zip")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Disable").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithContentDescription("Enable").fetchSemanticsNodes().size)
        vm.select("Dark.zip")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Enable").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Enable").performClick()
        waitOnMain { File(off.parentFile, "Dark.zip").isFile }
        assertTrue(on.isFile)
        assertFalse(off.exists())
        // The test packs declare no format the game surely reads, so they are listed as incompatible too.
        val listed = "resourcePacks:[\"vanilla\",\"file/Bright.zip\",\"file/Dark.zip\"]\nincompatibleResourcePacks:[\"file/Bright.zip\",\"file/Dark.zip\"]\n"
        waitOnMain { options.readText() == listed }
        assertEquals(listed, options.readText())
    }
}
