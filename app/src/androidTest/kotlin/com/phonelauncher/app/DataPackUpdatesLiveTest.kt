package com.phonelauncher.app

import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToLog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** An older Nullscape from Modrinth in a world's datapacks, switched off, then Check for updates and Update all on the page. */
@RunWith(AndroidJUnit4::class)
class DataPackUpdatesLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun tearDown() {
        scenario?.close()
    }

    @Test
    fun anOlderNullscapeInAWorldUpdatesInPlace() {
        val inst = runBlocking { live.installed(INSTANCE, "1.20.1", Loader.FABRIC) }
        val game = graph.paths().gameDir(inst.id)
        val saves = File(game, "saves").apply { deleteRecursively() }
        val packs = File(saves, "$WORLD/datapacks").apply { mkdirs() }

        val (old, newest) = runBlocking {
            val versions = graph.mods().versions("nullscape", inst, ProjectType.DATAPACK).filter { it.fileName.orEmpty().endsWith(".zip") }
            Log.i(TAG, "nullscape: ${versions.map { it.version }}")
            assumeTrue("Nullscape needs two data pack versions for 1.20.1", versions.size >= 2)
            versions.last() to versions.first()
        }
        val installer = graph.modInstaller()
        val file = runBlocking {
            installer.installDataPack(installer.fetch(old), old, inst, DataPackFolder.World(WORLD))
        }
        val off = File(packs, file.name + ".disabled")
        assertEquals(true, file.renameTo(off))
        val oldSha = sha1(off)
        Log.i(TAG, "seeded ${off.name} ${old.version}")

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val dataPacks = hasText("Data packs") and hasClickAction()
        waitFor(hasText(INSTANCE))
        until(20_000) {
            val card = compose.onAllNodes(hasText(INSTANCE) and hasClickAction())
            if (compose.onAllNodes(dataPacks).fetchSemanticsNodes().isEmpty() && card.fetchSemanticsNodes().isNotEmpty()) card.onFirst().performClick()
            compose.waitForIdle()
            compose.onAllNodes(dataPacks).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(dataPacks).onFirst().performClick()
        waitFor(hasText("Nullscape", substring = true))
        shot("d1-seeded")
        waitFor(hasContentDescription("Check for updates") and hasClickAction()).performClick()
        waitFor(hasText("Update all") and hasClickAction(), 60_000)
        shot("d2-update-found")
        compose.onAllNodes(hasText("Update all") and hasClickAction()).onFirst().performClick()
        until(180_000) { off.isFile && sha1(off) != oldSha }
        waitFor(hasText("${newest.version} · Modrinth"), 30_000)
        shot("d3-updated")

        assertEquals(listOf(off.name), packs.list().orEmpty().toList())
        assertNotEquals(oldSha, sha1(off))
        val meta = runBlocking { installer.metadataOf(inst, listOf(sha1(off))) }.values.single()
        Log.i(TAG, "updated to ${meta.version} (newest ${newest.version})")
        assertEquals(newest.versionId, meta.versionId)
        saves.deleteRecursively()
    }

    private fun sha1(f: File) = MessageDigest.getInstance("SHA-1").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun shot(name: String) = runBlocking { live.shot(name) }

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("d-timeout")
        runCatching { compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().printToLog(TAG, maxDepth = 40) }
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "DataPackUpdatesLiveTest"
        const val INSTANCE = "Fabric 1.20.1 shaders"
        const val WORLD = "Update check"
    }
}
