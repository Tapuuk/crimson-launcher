package com.phonelauncher.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Home's group headers on the real screen: three instances in two groups, one header collapsed across a restart. */
@RunWith(AndroidJUnit4::class)
class HomeGroupsDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val created = mutableListOf<String>()

    @Before fun setUp() = runBlocking {
        check(!DemoMode.marker(context).exists()) { "demo mode is on, and its fakes don't touch storage" }
        graph.startup().awaitMaintenance()
        graph.settings().update { it.copy(firstRunDone = true, collapsedGroups = emptySet()) }
    }

    @After fun cleanUp() = runBlocking {
        created.forEach { id -> graph.instances().get(id)?.let { graph.instances().delete(id) } }
        graph.settings().update { it.copy(collapsedGroups = emptySet()) }
    }

    private suspend fun instance(name: String, group: String) {
        val made = graph.instances().create(name, "1.21.1", Loader.FABRIC, "0.16.9", modpackSource = null)
        graph.instances().update(made.copy(installed = true, settings = made.settings.copy(group = group)))
        created += made.id
    }

    /** A group header, not the group's filter chip, which is checkable. */
    private fun header(name: String) = By.text(name).hasParent(By.clickable(true).checkable(false))

    private fun openHome() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        device.waitForIdle()
        PageSizeNotice.dismiss()
    }

    @Test fun twoGroupsShowTwoHeadersAndACollapsedOneStaysCollapsed() = runBlocking {
        instance("P4 Fabric one", "Modded")
        instance("P4 Fabric two", "Modded")
        instance("P4 Survival", "Survival")
        openHome()
        val modded = device.wait(Until.findObject(header("Modded")), 20_000)
        assertNotNull("no Modded header", modded)
        assertNotNull("no Survival header", device.wait(Until.findObject(header("Survival")), 5_000))
        assertNotNull(device.wait(Until.findObject(By.text("P4 Fabric one")), 5_000))

        modded.click()
        withTimeout(5_000) { while (graph.settings().settings.first().collapsedGroups != setOf("Modded")) delay(100) }
        // The launch bar may name the selected instance, so only the one created first is checked.
        assertTrue("Modded tiles still shown", device.wait(Until.gone(By.text("P4 Fabric one")), 5_000))
        device.takeScreenshot(File(context.filesDir, "home-groups.png"))

        openHome()
        assertNotNull(device.wait(Until.findObject(By.text("P4 Survival")), 20_000))
        assertFalse("collapse forgotten after a restart", device.hasObject(By.text("P4 Fabric one")))
        device.findObject(header("Modded")).click()
        assertNotNull(device.wait(Until.findObject(By.text("P4 Fabric one")), 5_000))
    }
}
