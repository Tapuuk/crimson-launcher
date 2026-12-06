package com.phonelauncher.content.modpack

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PackReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val index = """{"formatVersion":1,"game":"minecraft","name":"P","files":[],"dependencies":{"minecraft":"1.21.1"}}"""

    private fun pack(vararg extra: Pair<String, ByteArray>, indexJson: String = index): File =
        zipOf(File(tmp.root, "p${System.nanoTime()}.mrpack"), listOf("modrinth.index.json" to indexJson.toByteArray()) + extra)

    private fun tooBig(block: suspend () -> Unit): String = runBlocking {
        try {
            block()
            fail("expected ModpackTooBigException")
            ""
        } catch (e: ModpackTooBigException) {
            assertEquals("ERROR_MODPACK_TOO_BIG", e.code)
            e.message!!
        }
    }

    /** Rewrites the uncompressed size the central directory claims for [name], as a hostile zip would. */
    private fun understate(zip: File, name: String, claimed: Int) {
        val bytes = zip.readBytes()
        val nameBytes = name.toByteArray()
        val at = (0 until bytes.size - 46 - nameBytes.size).first { i ->
            bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 1.toByte() && bytes[i + 3] == 2.toByte() &&
                nameBytes.indices.all { bytes[i + 46 + it] == nameBytes[it] }
        }
        for (k in 0 until 4) bytes[at + 24 + k] = (claimed shr (8 * k)).toByte()
        zip.writeBytes(bytes)
    }

    @Test
    fun declaredOverrideSizeOverTheCapIsRefusedBeforeUnpacking() {
        val file = pack("overrides/big.bin" to ByteArray(5_000), "overrides/small.txt" to ByteArray(10))
        val message = tooBig { PackReader(PackLimits(maxOverrideBytes = 1_000)).read(file) }
        assertTrue(message, "declare" in message)
    }

    @Test
    fun understatedSizeIsCaughtWhileStreaming() = runBlocking {
        val file = pack("overrides/big.bin" to ByteArray(5_000))
        understate(file, "overrides/big.bin", 10)
        val reader = PackReader(PackLimits(maxOverrideBytes = 1_000))
        val contents = reader.read(file)
        assertEquals(setOf("big.bin"), contents.overrides.keys)
        val out = File(tmp.root, "game")
        tooBig { reader.extract(file, contents.overrides, out) {} }
        Unit
    }

    @Test
    fun understatedModJarIsCaughtWhileHashing() {
        val file = pack("overrides/mods/big.jar" to ByteArray(5_000))
        understate(file, "overrides/mods/big.jar", 10)
        tooBig { PackReader(PackLimits(maxOverrideBytes = 1_000)).read(file) }
    }

    @Test
    fun tooManyZipEntries() {
        val file = pack(*(1..6).map { "overrides/f$it.txt" to ByteArray(1) }.toTypedArray())
        tooBig { PackReader(PackLimits(maxZipEntries = 5)).read(file) }
    }

    @Test
    fun tooManyOverrideFiles() {
        val file = pack(*(1..3).map { "overrides/f$it.txt" to ByteArray(1) }.toTypedArray())
        tooBig { PackReader(PackLimits(maxOverrideFiles = 2)).read(file) }
        runBlocking { assertEquals(3, PackReader(PackLimits(maxOverrideFiles = 3)).read(file).overrides.size) }
    }

    @Test
    fun tooManyIndexFiles() {
        val files = (1..3).joinToString(",") { """{"path":"mods/m$it.jar","hashes":{"sha1":"${"a".repeat(40)}"},"downloads":[]}""" }
        val file = pack(indexJson = index.replace("\"files\":[]", "\"files\":[$files]"))
        tooBig { PackReader(PackLimits(maxIndexFiles = 2)).read(file) }
    }

    @Test
    fun oversizedIndexIsRefusedEvenWhenItsHeaderLies() {
        val big = index.replace("\"name\":\"P\"", "\"name\":\"${"P".repeat(500)}\"")
        tooBig { PackReader(PackLimits(maxIndexBytes = 100)).read(pack(indexJson = big)) }
        val lying = pack(indexJson = big)
        understate(lying, "modrinth.index.json", 50)
        tooBig { PackReader(PackLimits(maxIndexBytes = 100)).read(lying) }
    }

    @Test
    fun defaultLimitsAreGenerousEnoughForARealPack() = runBlocking {
        val limits = PackLimits()
        assertEquals(100_000, limits.maxZipEntries)
        assertEquals(10_000, limits.maxIndexFiles)
        val contents = PackReader().read(pack("overrides/options.txt" to ByteArray(10), "overrides/mods/a.jar" to ByteArray(10)))
        assertEquals(2, contents.overrides.size)
        assertEquals(listOf("mods/a.jar"), contents.overrideMods.map { it.path })
    }
}
