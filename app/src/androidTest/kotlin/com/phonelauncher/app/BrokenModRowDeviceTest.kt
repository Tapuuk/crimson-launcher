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
import com.phonelauncher.core.model.Loader
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A mod the compat rules mark BROKEN must open, show its menu and delete without the app quitting. Needs `-e brokenModJar <path>`. */
@RunWith(AndroidJUnit4::class)
class BrokenModRowDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test fun controlifyOn26RowOpensAndDeletes() = runBlocking {
        val jar = InstrumentationRegistry.getArguments().getString("brokenModJar")?.let(::File)
        assumeTrue("needs -e brokenModJar <jar>", jar?.isFile == true)
        graph.startup().awaitMaintenance()
        graph.settings().update { it.copy(firstRunDone = true) }
        val name = "Broken mod ${System.nanoTime() % 10_000}"
        val instance = graph.instances().create(name, "26.3", Loader.FABRIC, "0.18.4", modpackSource = null).copy(installed = true)
        graph.instances().update(instance)
        try {
            val mods = File(graph.paths().gameDir(instance.id), "mods").apply { mkdirs() }
            val target = File(mods, jar!!.name)
            jar.copyTo(target, overwrite = true)

            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            device.waitForIdle()
            PageSizeNotice.dismiss()
            device.wait(Until.findObject(By.text(name)), 20_000)!!.click()
            device.wait(Until.findObject(By.text("Mods")), 10_000)!!.click()
            device.wait(Until.findObjects(By.text("Mods")), 10_000)
            val labels = device.findObjects(By.text("Mods"))
            val card = labels.maxByOrNull { it.visibleBounds.top }!!
            device.click(card.visibleBounds.centerX(), card.visibleBounds.centerY())
            device.waitForIdle()
            Thread.sleep(2000)
            device.takeScreenshot(File(context.filesDir, "broken-mod-after-card.png"))
            val row = device.wait(Until.findObject(By.textContains("ontrolify")), 30_000)
            device.takeScreenshot(File(context.filesDir, "broken-mod-list.png"))
            assertNotNull("no Controlify row", row)
            row.click()
            device.waitForIdle()
            device.takeScreenshot(File(context.filesDir, "broken-mod-detail.png"))
            assertAlive("after tapping the row")
            device.pressBack()
            device.waitForIdle()
            val again = device.wait(Until.findObject(By.textContains("ontrolify")), 10_000)
            assertNotNull(again)
            again.longClick()
            device.waitForIdle()
            device.takeScreenshot(File(context.filesDir, "broken-mod-menu.png"))
            assertAlive("after the long press")
            device.wait(Until.findObject(By.desc("Remove")), 5_000)!!.click()
            device.waitForIdle()
            device.takeScreenshot(File(context.filesDir, "broken-mod-confirm.png"))
            assertAlive("after Remove")
            device.findObject(By.text("Remove"))?.click()
            device.waitForIdle()
            assertAlive("after confirming Remove")
            val end = System.currentTimeMillis() + 15_000
            while (target.exists() && System.currentTimeMillis() < end) Thread.sleep(200)
            assertFalse("the jar is still in the mods folder", target.exists())
        } finally {
            if (InstrumentationRegistry.getArguments().getString("keep") != "true") graph.instances().delete(instance.id)
        }
    }

    private fun assertAlive(step: String) {
        assertFalse("the app quit $step", device.findObject(By.textContains("has stopped")) != null || device.findObject(By.text("App info")) != null)
        assertTrue("the app is not in front $step", device.wait(Until.hasObject(By.pkg(context.packageName)), 5_000))
    }
}
