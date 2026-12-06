package com.phonelauncher.engine

import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.launch.ForgeFmlConfig
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgeFmlConfigTest {
    @Test
    fun writesTheFullConfigForForge117Only() {
        val dir = Files.createTempDirectory("fml").toFile()
        try {
            ForgeFmlConfig.prepare(dir, Loader.FORGE, "1.20.1")
            ForgeFmlConfig.prepare(dir, Loader.NEOFORGE, "1.17.1")
            assertFalse(File(dir, "config/fml.toml").exists())
            ForgeFmlConfig.prepare(dir, Loader.FORGE, "1.17.1")
            val text = File(dir, "config/fml.toml").readText()
            assertEquals(ForgeFmlConfig.CONTENT, text)
            assertTrue(text.contains("defaultConfigPath = \"defaultconfigs\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keepsAConfigThePlayerHas() {
        val dir = Files.createTempDirectory("fml").toFile()
        try {
            val file = File(dir, "config/fml.toml").apply { parentFile.mkdirs(); writeText("maxThreads = 2\n") }
            ForgeFmlConfig.prepare(dir, Loader.FORGE, "1.17")
            assertEquals("maxThreads = 2\n", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
