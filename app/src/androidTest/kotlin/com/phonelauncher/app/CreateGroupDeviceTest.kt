package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** New instance's group and icon picks on the real screen: an existing group is offered, and each pick shows once made. */
@RunWith(AndroidJUnit4::class)
class CreateGroupDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private var grouped: String? = null
    private var player: String? = null

    @Before fun setUp() = runBlocking {
        check(!DemoMode.marker(context).exists()) { "demo mode is on, and its fakes don't touch storage" }
        graph.startup().awaitMaintenance()
        graph.settings().update { it.copy(firstRunDone = true) }
        // New instance asks to sign in when no account may download; the live tests' offline player is enough.
        val had = graph.accounts().accounts.first().any { it.isOffline && it.username == LivePlay.PLAYER }
        LivePlay().offlinePlayer()
        if (!had) player = graph.accounts().accounts.first().first { it.isOffline && it.username == LivePlay.PLAYER }.id
        val made = graph.instances().create("C2 grouped", "1.21.1", Loader.FABRIC, "0.16.9", modpackSource = null)
        graph.instances().update(made.copy(installed = true, settings = made.settings.copy(group = "Modded")))
        grouped = made.id
    }

    @After fun cleanUp() = runBlocking {
        grouped?.let { graph.instances().delete(it) }
        player?.let { graph.accounts().signOut(it) }
        Unit
    }

    @Test fun theGroupPickOffersExistingGroupsAndShowsThePick() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        device.waitForIdle()
        PageSizeNotice.dismiss()
        val add = device.wait(Until.findObject(By.desc("Add instance")), 20_000)
        assertNotNull("no Add instance", add)
        add.click()
        device.wait(Until.findObject(By.text("Custom")), 5_000)?.click() ?: error("no Custom in the add menu")

        val noGroup = scrollTo("No group")
        noGroup.click()
        val modded = device.wait(Until.findObject(By.text("Modded")), 5_000)
        assertNotNull("Modded isn't offered", modded)
        modded.click()
        device.findObject(By.text("Save")).click()
        assertNotNull("the pick doesn't show", device.wait(Until.findObject(By.text("Modded")), 5_000))
        device.takeScreenshot(File(context.filesDir, "create-group.png"))
    }

    @Test fun theIconPickShowsThePickedIcon() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        device.waitForIdle()
        PageSizeNotice.dismiss()
        val add = device.wait(Until.findObject(By.desc("Add instance")), 20_000)
        assertNotNull("no Add instance", add)
        add.click()
        device.wait(Until.findObject(By.text("Custom")), 5_000)?.click() ?: error("no Custom in the add menu")

        scrollTo("Default").click()
        assertNotNull("the icon sheet doesn't open", device.wait(Until.findObject(By.text("Choose image")), 5_000))
        device.findObject(By.desc("TNT")).click()
        assertNotNull("the pick doesn't show", device.wait(Until.findObject(By.text("TNT")), 5_000))
        device.takeScreenshot(File(context.filesDir, "create-icon.png"))
    }

    private fun scrollTo(text: String): androidx.test.uiautomator.UiObject2 {
        repeat(10) {
            device.wait(Until.findObject(By.text(text)), 2_000)?.let { return it }
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.8f)
        }
        device.takeScreenshot(File(context.filesDir, "create-group.png"))
        error("no $text row")
    }
}
