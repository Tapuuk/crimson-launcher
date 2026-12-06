package com.phonelauncher.engine

import com.phonelauncher.engine.launch.ForgeSplash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ForgeSplashTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun splash(dir: File) = File(dir, "config/splash.properties")

    @Test
    fun appliesToForgeFrom1_7_10NotToOtherLoaders() {
        assertTrue(ForgeSplash.applies(listOf("--tweakClass", "net.minecraftforge.fml.common.launcher.FMLTweaker")))
        assertTrue(ForgeSplash.applies(listOf("--tweakClass", "cpw.mods.fml.common.launcher.FMLTweaker")))
        assertFalse(ForgeSplash.applies(listOf("net.minecraft.client.main.Main")))
    }

    @Test
    fun createsTheFileWhenThereIsNone() {
        val dir = tmp.newFolder()
        ForgeSplash.turnOff(dir)
        assertEquals("enabled=false\n", splash(dir).readText())
    }

    @Test
    fun flipsEnabledAndKeepsTheOtherSettings() {
        val dir = tmp.newFolder()
        splash(dir).apply { parentFile.mkdirs() }.writeText("#Splash screen properties\nenabled=true\nrotate=false\nshowMemory=true\n")
        ForgeSplash.turnOff(dir)
        assertEquals("#Splash screen properties\nenabled=false\nrotate=false\nshowMemory=true\n", splash(dir).readText())
    }

    @Test
    fun addsTheKeyWhenTheFileLacksIt() {
        val dir = tmp.newFolder()
        splash(dir).apply { parentFile.mkdirs() }.writeText("rotate=false\n")
        ForgeSplash.turnOff(dir)
        assertEquals("rotate=false\nenabled=false\n", splash(dir).readText())
    }

    @Test
    fun leavesAnAlreadyOffFileUntouched() {
        val dir = tmp.newFolder()
        val f = splash(dir).apply { parentFile.mkdirs() }
        f.writeText("enabled=false\n")
        f.setLastModified(1000)
        ForgeSplash.turnOff(dir)
        assertEquals(1000L, f.lastModified())
    }
}
