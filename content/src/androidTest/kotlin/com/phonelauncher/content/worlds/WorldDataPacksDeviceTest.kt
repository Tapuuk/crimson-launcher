package com.phonelauncher.content.worlds

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The data pack layer on the oldest Android the app runs on, where only Java 8 file APIs exist. */
@RunWith(AndroidJUnit4::class)
class WorldDataPacksDeviceTest {
    private val game = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "datapacks-device-test")

    @After fun cleanUp() {
        game.deleteRecursively()
    }

    private fun zip(vararg names: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> names.forEach { z.putNextEntry(ZipEntry(it)); z.write("""{"pack":{"description":"x"}}""".toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test
    fun listsSwitchesAndAddsPacks() {
        val datapacks = File(game, "saves/World/datapacks").apply { mkdirs() }
        File(datapacks, "loot.zip").writeBytes(zip("pack.mcmeta"))
        File(datapacks, "Towers").mkdirs()
        File(datapacks, "Towers/pack.mcmeta").writeText("""{"pack":{"description":"Tall"}}""")
        val packs = WorldStore(game).dataPacks("World")

        assertEquals(listOf("loot.zip", "Towers"), packs.list().map { it.name })

        packs.setEnabled("Towers", false)
        packs.setEnabled("loot.zip", false)
        assertEquals(listOf(false, false), packs.list().map { it.enabled })
        assertTrue(File(game, "saves/World/datapacks.disabled/Towers/pack.mcmeta").isFile)

        packs.add(zip("pack.mcmeta").inputStream(), "trees.zip")
        val nested = runCatching { packs.add(zip("Trees/pack.mcmeta").inputStream(), "nested.zip") }.exceptionOrNull()
        assertEquals("Trees", (nested as NotADataPackException).nestedIn)
        assertEquals(listOf("loot.zip", "Towers", "trees.zip"), packs.list().map { it.name })
    }
}
