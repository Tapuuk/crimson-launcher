package com.phonelauncher.content.modpack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PackAssemblyLimitsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limits = PackLimits(maxEntryBytes = 1_000, maxOverrideBytes = 1_500)

    private fun tooBig(block: () -> Unit) {
        try {
            block()
        } catch (e: ModpackTooBigException) {
            return
        }
        throw AssertionError("expected ModpackTooBigException")
    }

    @Test
    fun technicMergeStopsAtAnOversizedFile() {
        val zip = zipOf(File(tmp.root, "a.zip"), listOf("mods/big.jar" to ByteArray(1_001)))
        val target = File(tmp.root, "merged.zip")
        tooBig { TechnicFormat.merge(target, listOf(zip), limits) }
        assertFalse(target.exists())
    }

    @Test
    fun technicMergeStopsWhenAllFilesTogetherAreTooBig() {
        val one = zipOf(File(tmp.root, "a.zip"), listOf("mods/a.jar" to ByteArray(800)))
        val two = zipOf(File(tmp.root, "b.zip"), listOf("mods/b.jar" to ByteArray(800)))
        val target = File(tmp.root, "merged.zip")
        tooBig { TechnicFormat.merge(target, listOf(one, two), limits) }
        assertFalse(target.exists())
    }

    @Test
    fun atlauncherWriteStopsAtAnOversizedFile() {
        val configs = zipOf(File(tmp.root, "configs.zip"), listOf("config/big.cfg" to ByteArray(1_001)))
        val target = File(tmp.root, "pack.zip")
        tooBig { AtlauncherFormat.write(target, "{}".toByteArray(), configs, emptyList(), limits) }
        assertFalse(target.exists())
    }

    @Test
    fun atlauncherWriteStopsWhenAllFilesTogetherAreTooBig() {
        val configs = zipOf(File(tmp.root, "configs.zip"), listOf("config/a.cfg" to ByteArray(800)))
        val extract = zipOf(File(tmp.root, "extract.zip"), listOf("b.jar" to ByteArray(800)))
        val mod = AtlMod(name = "x", file = "extract.zip", type = "extract", extractTo = "mods")
        val target = File(tmp.root, "pack.zip")
        tooBig { AtlauncherFormat.write(target, "{}".toByteArray(), configs, listOf(extract to mod), limits) }
        assertFalse(target.exists())
    }

    @Test
    fun packsUnderTheLimitsAreWritten() {
        val one = zipOf(File(tmp.root, "a.zip"), listOf("mods/a.jar" to ByteArray(700)))
        val two = zipOf(File(tmp.root, "b.zip"), listOf("mods/b.jar" to ByteArray(700)))
        val target = File(tmp.root, "merged.zip")
        TechnicFormat.merge(target, listOf(one, two), limits)
        assertEquals(2, java.util.zip.ZipFile(target).use { it.size() })
    }
}
