package com.phonelauncher.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.instance.CopyParts
import com.phonelauncher.app.instance.InstanceShortcuts
import com.phonelauncher.app.instance.OpsResult
import com.phonelauncher.app.instance.PlayShortcutActivity
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** Instance actions on real storage and the real Home screen. */
@RunWith(AndroidJUnit4::class)
class InstanceActionsDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val created = mutableListOf<String>()

    @Before fun setUp() = runBlocking {
        check(!DemoMode.marker(context).exists()) { "demo mode is on, and its fakes don't touch storage" }
        graph.startup().awaitMaintenance()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun cleanUp() {
        runBlocking { created.forEach { id -> graph.instances().get(id)?.let { graph.instances().delete(id) } } }
    }

    /** Marked installed, or startup's sweep of unfinished installs deletes it in the next process. */
    private suspend fun installed(name: String): Instance {
        val instance = graph.instances().create(name, "1.21.1", Loader.FABRIC, "0.16.9", modpackSource = null).copy(installed = true)
        graph.instances().update(instance)
        return instance
    }

    private suspend fun instance(name: String): Instance {
        val instance = installed(name)
        created += instance.id
        val game = graph.paths().gameDir(instance.id)
        listOf("saves/World/level.dat", "options.txt", "mods/a.jar", "servers.dat").forEach {
            File(game, it).apply { parentFile!!.mkdirs() }.writeText(it)
        }
        return instance
    }

    @Test fun copyWithWorldsOffHasNoSaves() = runBlocking {
        val source = instance("P2 copy source")
        val copy = graph.instanceOps().copy(source.id, "P2 copy", CopyParts(worlds = false))
        assertNotNull(copy)
        created += copy!!.id
        val game = graph.paths().gameDir(copy.id)
        assertFalse(File(game, "saves").exists())
        assertTrue(File(game, "options.txt").isFile)
        assertTrue(File(game, "mods/a.jar").isFile)
        assertTrue(File(graph.paths().gameDir(source.id), "saves/World/level.dat").isFile)
        assertEquals("P2 copy", graph.instances().get(copy.id)?.name)
    }

    /** First half of the force-stop check; the run script force-stops the app and then runs [renameSurvivedForceStop]. */
    @Test fun renameBeforeForceStop() = runBlocking {
        val instance = installed("P2 rename")
        assertEquals(OpsResult.DONE, graph.instanceOps().rename(instance.id, "P2 renamed"))
        renameMarker().writeText(instance.id)
    }

    @Test fun renameSurvivedForceStop() = runBlocking {
        val marker = renameMarker()
        assumeTrue("runs after renameBeforeForceStop and a force-stop", marker.isFile)
        val id = marker.readText()
        marker.delete()
        created += id
        assertEquals("P2 renamed", graph.instances().get(id)?.name)
    }

    private fun renameMarker() = File(context.filesDir, "p2-rename-id")

    @Test fun deleteThenUndoKeepsTheFolderAndTheRow() = runBlocking {
        val name = "P2 undo ${System.nanoTime() % 10_000}"
        val instance = instance(name)
        openHome()
        menuItem(name, "Delete")
        device.wait(Until.findObject(By.text("Delete")), 5_000)?.click()
        assertNotNull(device.wait(Until.findObject(By.text("Deleted $name")), 10_000))
        device.findObject(By.text("Undo")).click()
        assertNotNull(device.wait(Until.findObject(By.text(name)), 10_000))
        withTimeout(10_000) { while (graph.instanceOps().pending.value.isNotEmpty()) delay(100) }
        assertNotNull(graph.instances().get(instance.id))
        assertTrue(File(graph.paths().gameDir(instance.id), "saves/World/level.dat").isFile)
    }

    @Test fun changeGroupFromTheHomeMenu() = runBlocking {
        val name = "P group ${System.nanoTime() % 10_000}"
        val instance = instance(name)
        openHome()
        menuItem(name, "Change group")
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
        assertNotNull("no New group field", field)
        field.text = "Phone tests"
        device.takeScreenshot(File(context.filesDir, "change-group.png"))
        device.findObject(By.text("Save")).click()
        withTimeout(10_000) { while (graph.instances().get(instance.id)?.settings?.group != "Phone tests") delay(100) }
        assertTrue(device.wait(Until.gone(By.text("New group")), 5_000))
    }

    @Test fun deleteWithoutUndoRemovesTheFolderAfterTheSnackbar() = runBlocking {
        val name = "P2 delete ${System.nanoTime() % 10_000}"
        val instance = instance(name)
        val game = graph.paths().gameDir(instance.id)
        openHome()
        menuItem(name, "Delete")
        device.wait(Until.findObject(By.text("Delete")), 5_000)?.click()
        assertNotNull(device.wait(Until.findObject(By.text("Deleted $name")), 10_000))
        assertTrue("deleted before the Snackbar closed", game.isDirectory)
        withTimeout(40_000) { while (game.exists() || graph.instances().get(instance.id) != null) delay(100) }
        assertTrue(device.wait(Until.gone(By.text("Deleted $name")), 5_000))
        assertNull(graph.instances().get(instance.id))
    }

    @Test fun pinnedShortcutStartsTheInstance() = runBlocking {
        val name = "P2 pin ${System.nanoTime() % 10_000}"
        val instance = instance(name)
        openHome()
        menuItem(name, "Create shortcut")
        // Older launchers title the dialog "Add to Home screen" and its button says "Add automatically"; newer ones put "Add to home screen" on the button.
        val labels = By.text(Pattern.compile("(?i)add( automatically| to home screen)?"))
        assertTrue("no pin dialog", device.wait(Until.hasObject(labels), 10_000))
        val found = device.findObjects(labels)
        val add = listOf("add automatically", "add", "add to home screen").firstNotNullOfOrNull { label -> found.firstOrNull { it.text.equals(label, ignoreCase = true) } }
        assertNotNull("no pin button", add)
        add!!.click()
        val shortcuts = context.getSystemService(ShortcutManager::class.java)
        withTimeout(10_000) { while (shortcuts.pinnedShortcuts.none { it.id == InstanceShortcuts.id(instance.id) }) delay(200) }

        device.pressHome()
        val icon = device.wait(Until.findObject(By.text(name)), 10_000)
        assertNotNull("shortcut not on the home screen", icon)
        icon.click()
        withTimeout(20_000) { while (graph.launcher().state.value.instanceId() != instance.id) delay(50) }
        graph.launcher().cancel()
        withTimeout(10_000) { while (graph.launcher().busy) delay(100) }

        assertEquals(OpsResult.DONE, graph.instanceOps().rename(instance.id, "$name renamed"))
        val renamed = shortcuts.pinnedShortcuts.first { it.id == InstanceShortcuts.id(instance.id) }
        assertEquals("$name renamed", renamed.shortLabel?.toString())

        assertTrue(graph.instanceOps().requestDelete(instance.id))
        graph.instanceOps().commitDelete(instance.id)
        withTimeout(10_000) { while (graph.instances().get(instance.id) != null) delay(100) }
        // The shortcut is disabled just after the row goes.
        val retired = withTimeout(5_000) {
            var info = shortcuts.pinnedShortcuts.first { it.id == InstanceShortcuts.id(instance.id) }
            while (info.isEnabled) {
                delay(100)
                info = shortcuts.pinnedShortcuts.first { it.id == InstanceShortcuts.id(instance.id) }
            }
            info
        }
        assertEquals("Instance deleted", retired.disabledMessage?.toString())
    }

    @Test fun otherAppsCannotStartAGame() = runBlocking {
        val instance = instance("P2 intent ${System.nanoTime() % 10_000}")
        val play = "-a ${InstanceShortcuts.ACTION_PLAY} --es ${InstanceShortcuts.EXTRA_INSTANCE_ID} ${instance.id}"
        val pkg = context.packageName
        assertFalse(
            "PlayShortcutActivity must not be exported",
            context.packageManager.getActivityInfo(ComponentName(context, PlayShortcutActivity::class.java), 0).exported,
        )
        shell("am start -n $pkg/${MainActivity::class.java.name} $play")
        repeat(30) {
            assertFalse("${MainActivity::class.java.name} started the game for the shell", graph.launcher().state.value.instanceId() == instance.id)
            delay(100)
        }
    }

    /** Reads all the output: closing the pipe early makes API 26 kill the test process when `am` writes an error. */
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    private fun openHome() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        device.waitForIdle()
        PageSizeNotice.dismiss()
    }

    private fun menuItem(tile: String, item: String) {
        val node = device.wait(Until.findObject(By.text(tile)), 20_000)
        assertNotNull("no $tile tile", node)
        node.longClick()
        val entry = device.wait(Until.findObject(By.text(item)), 10_000)
        assertNotNull("no $item in the menu", entry)
        entry.click()
    }

    private fun LaunchState.instanceId(): String? = when (this) {
        LaunchState.Idle -> null
        is LaunchState.Working -> instanceId
        is LaunchState.Playing -> instanceId
        is LaunchState.NoPicture -> instanceId
        is LaunchState.Hung -> instanceId
        is LaunchState.NeedsSignIn -> instanceId
        is LaunchState.ChooseAccount -> instanceId
        is LaunchState.LowMemory -> instanceId
        is LaunchState.Crashed -> instanceId
        is LaunchState.Failed -> instanceId
    }
}
