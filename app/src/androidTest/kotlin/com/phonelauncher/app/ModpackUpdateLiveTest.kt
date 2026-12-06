package com.phonelauncher.app

import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.core.model.Instance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.FixMethodOrder
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.zip.ZipFile
import kotlin.random.Random

/**
 * Installs an older version of a real Modrinth pack from Browse, plays the part of a player who made a world and changed
 * options.txt, then installs the newer version from Browse and picks Update in the dialog that offers the instance.
 */
/** The steps run in name order and share the instance through the app's data. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@RunWith(AndroidJUnit4::class)
class ModpackUpdateLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private var scenario: ActivityScenario<MainActivity>? = null
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val reviewInstall = hasText("Install", substring = true) and hasText("mod", substring = true) and hasClickAction()

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun tearDown() {
        graph.installWork().cancelModpack()
        scenario?.close()
    }

    @Test
    fun step1_theOldVersionInstallsFromBrowseAndThePlayerMakesAWorldAndChangesOptions() {
        packInstances().forEach { runBlocking { graph.instances().delete(it.id) } }
        launch()
        installFromBrowse(OLD)
        waitFor(reviewInstall, 240_000).performClick()
        val instance = runBlocking {
            val made = withTimeout(120_000) { while (packInstances().isEmpty()) kotlinx.coroutines.delay(500); packInstances().single() }
            val end = withTimeout(LivePlay.INSTALL_MS) { graph.installWork().modpack().first { it is InstallStatus.Done || it is InstallStatus.Failed } }
            assertTrue("install of $OLD: $end", end is InstallStatus.Done)
            graph.instances().get(made.id)!!
        }
        val game = graph.paths().gameDir(instance.id)
        Log.i(TAG, "installed ${instance.name} ${instance.loader} ${instance.loaderVersion}; mods ${File(game, "mods").list()?.sorted()}")
        assertEquals(OLD, runBlocking { graph.managedPacks().load(instance.id) }?.version)

        File(game, WORLD).apply { parentFile!!.mkdirs(); writeBytes(world()) }
        val options = File(game, "options.txt")
        assertTrue("the pack ships options.txt", options.isFile)
        val changed = options.readLines().filterNot { it.startsWith("fov:") }.plus("fov:0.123").joinToString("\n")
        options.writeText(changed)
        expectedOptions.writeText(changed)
    }

    @Test
    fun step2_theModpackPageShowsTheOldVersion() {
        val instance = packInstances().single()
        launch()
        openModpackPage(instance.name)
        waitFor(hasText(OLD))
        shot("c7-real-before")
        // The newest version overall is for another Minecraft version; the page starts on the newest for 1.21.1.
        waitFor(hasText(NEW) and isSelected(), 60_000)
        compose.onNodeWithText("Up to date").assertDoesNotExist()
        shot("c7-pick-newest-for-this-minecraft")
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Other Minecraft versions"))
        waitFor(hasText("back up worlds first", substring = true))
        shot("c7-pick-other-versions")
    }

    @Test
    fun step3_updatingFromBrowseKeepsTheWorldAndOptionsAndBacksUpWhatChanged() {
        val instance = packInstances().single()
        val game = graph.paths().gameDir(instance.id)
        launch()
        installFromBrowse(NEW)
        // The choice comes before the review, in a dialog window the compose rule can't see; its clock still has to run.
        until(240_000) { device.hasObject(By.text("Update an existing instance?")) }
        assertNotNull(device.findObject(By.text("$OLD to $NEW")))
        shot("c7-real-dialog")
        device.findObject(By.text("Update ${instance.name}")).click()
        waitFor(hasText("Current version"), 60_000)
        val end = runBlocking {
            withTimeout(LivePlay.INSTALL_MS) { graph.installWork().modpackUpdate(instance.id).first { it is InstallStatus.Done || it is InstallStatus.Failed } }
        }
        assertTrue("update to $NEW: $end", end is InstallStatus.Done)
        waitFor(hasText("Updated to $NEW.", substring = true), 30_000)
        shot("c7-real-after")
        waitFor(hasText("Up to date"), 60_000)
        waitFor(hasText("No newer version for Minecraft 1.21.1 with Fabric."))
        shot("c7-pick-up-to-date")

        val after = runBlocking { graph.instances().get(instance.id)!! }
        val mods = File(game, "mods").list().orEmpty().toSet()
        Log.i(TAG, "updated ${after.name} ${after.loader} ${after.loaderVersion}; mods ${mods.sorted()}")
        val pack = runBlocking { graph.managedPacks().load(instance.id) }!!
        assertEquals(NEW, pack.version)
        assertEquals(NEW_ID, pack.versionId)
        assertEquals("0.20.1", after.loaderVersion)
        assertTrue(mods.toString(), "fabric-api-0.116.18+1.21.1.jar" in mods)
        assertFalse(mods.toString(), "fabric-api-0.116.17+1.21.1.jar" in mods)
        assertEquals(1, packInstances().size)

        assertArrayEquals("the world is untouched", world(), File(game, WORLD).readBytes())
        assertEquals("options.txt is the player's", expectedOptions.readText(), File(game, "options.txt").readText())

        val backups = File(graph.paths().instancesDir, "${instance.id}/modpack-backups").listFiles { f -> f.name.endsWith(".zip") }.orEmpty()
        assertEquals(backups.map { it.name }.toString(), 1, backups.size)
        val saved = ZipFile(backups.single()).use { zip -> zip.entries().toList().map { it.name } }
        Log.i(TAG, "backup ${backups.single().name}: $saved")
        assertTrue(saved.toString(), saved.any { it.endsWith("mods/fabric-api-0.116.17+1.21.1.jar") })
        assertTrue(saved.toString(), saved.none { "saves/" in it || it.endsWith("/options.txt") })
    }

    @Test
    fun step4_aPastedVersionLinkUpdatesThePack() {
        val instance = packInstances().single()
        launch()
        openModpackPage(instance.name)
        waitFor(hasText(NEW))
        waitFor(hasContentDescription("More options") and hasClickAction()).performClick()
        waitFor(hasText("Update from link") and hasClickAction()).performClick()
        waitFor(hasSetTextAction()).performTextInput("https://modrinth.com/modpack/$SLUG")
        waitFor(hasText("Next") and hasClickAction()).performClick()
        waitFor(hasText("This link is the pack's page", substring = true), 30_000)
        shot("c7-link-pack-page")

        waitFor(hasSetTextAction()).performTextReplacement("https://modrinth.com/modpack/$SLUG/version/$OLD")
        shot("c7-link-pasted")
        waitFor(hasText("Next") and hasClickAction()).performClick()
        waitFor(hasText("Update to $OLD"), 30_000)
        shot("c7-link-confirm")
        compose.onAllNodes(hasText("Update") and hasClickAction()).onFirst().performClick()
        val end = runBlocking {
            withTimeout(LivePlay.INSTALL_MS) { graph.installWork().modpackUpdate(instance.id).first { it is InstallStatus.Done || it is InstallStatus.Failed } }
        }
        assertTrue("update to $OLD from a link: $end", end is InstallStatus.Done)
        waitFor(hasText("Updated to $OLD.", substring = true), 30_000)
        waitFor(hasText(NEW) and isSelected(), 60_000)
        compose.onNodeWithText("Up to date").assertDoesNotExist()
        shot("c7-link-after")
        val pack = runBlocking { graph.managedPacks().load(instance.id) }!!
        assertEquals(OLD, pack.version)
        assertEquals("0.19.5", runBlocking { graph.instances().get(instance.id)!! }.loaderVersion)
        assertArrayEquals("the world is untouched", world(), File(graph.paths().gameDir(instance.id), WORLD).readBytes())
    }

    private val expectedOptions get() = File(live.context.filesDir, "c7-expected-options.txt")

    private fun world() = Random(7).nextBytes(256 shl 10)

    private fun packInstances(): List<Instance> = runBlocking {
        graph.instances().instances().first().filter { graph.managedPacks().load(it.id)?.projectId == PROJECT }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun installFromBrowse(version: String) = try {
        browseAndInstall(version)
    } catch (e: IllegalArgumentException) {
        // Compose sometimes loses a search result row mid-layout ("LayoutNode … not found in RectList"); start Browse over once.
        if ("RectList" !in e.message.orEmpty()) throw e
        Log.w(TAG, "Browse layout failed, trying again: ${e.message}")
        scenario?.close()
        launch()
        browseAndInstall(version)
    }

    private fun browseAndInstall(version: String) {
        waitFor(hasContentDescription("Add instance") and hasClickAction()).performClick()
        waitFor(hasText("Modrinth") and hasClickAction()).performClick()
        waitFor(hasText("Search Modrinth")).performClick()
        waitFor(hasSetTextAction()).performTextInput(QUERY)
        waitFor(hasText(PACK) and hasClickAction(), 30_000).performClick()
        waitFor(hasText("Versions"), 30_000)
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(version))
        val row = compose.onAllNodes(hasText(version)).onFirst().fetchSemanticsNode().boundsInRoot
        val install = hasText("Install") and hasClickAction()
        val i = compose.onAllNodes(install).fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.top < row.bottom && it.boundsInRoot.bottom > row.top }
        assertTrue("no Install button on the $version row", i >= 0)
        compose.onAllNodes(install)[i].performClick()
    }

    private fun openModpackPage(name: String) {
        waitFor(hasText(name) and hasClickAction(), 30_000).performClick()
        waitFor(hasContentDescription("More options") and hasClickAction()).performClick()
        waitFor(hasText("Modpack") and hasClickAction()).performClick()
        waitFor(hasText("Current version"), 30_000)
    }

    private fun shot(name: String) {
        PageSizeNotice.dismiss()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { Shots.save(name, it) }
    }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("c7-real-timeout")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "ModpackUpdateLiveTest"
        const val PROJECT = "ddF4bxsz"
        const val QUERY = "optimizationn"
        const val PACK = "Optimization"
        const val SLUG = "optimizationn"
        const val OLD = "Sodium-1.21.1-8.42"
        const val NEW = "Sodium-1.21.1-8.43"
        const val NEW_ID = "dQ7gxNLB"
        const val WORLD = "saves/Update test/level.dat"
    }
}
