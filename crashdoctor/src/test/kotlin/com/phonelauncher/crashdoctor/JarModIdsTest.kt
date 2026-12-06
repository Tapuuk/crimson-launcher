package com.phonelauncher.crashdoctor

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class JarModIdsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun jar(vararg entries: Pair<String, String>) =
        File(tmp.root, "m${System.nanoTime()}.jar").apply { writeBytes(zip(entries.associate { it.first to it.second.toByteArray() })) }

    @Test
    fun fabricIdAndProvides() {
        val f = jar("fabric.mod.json" to """{"schemaVersion":1,"id":"Cloth-Config","provides":["cloth-config2"],}""")
        assertEquals(setOf("cloth-config", "cloth-config2"), JarModIds.read(f))
    }

    @Test
    fun quiltIdAndObjectProvides() {
        val f = jar("quilt.mod.json" to """{"quilt_loader":{"id":"qsl","provides":[{"id":"quilted_fabric_api"},"fabric"]}}""")
        assertEquals(setOf("qsl", "quilted_fabric_api", "fabric"), JarModIds.read(f))
    }

    @Test
    fun modsTomlTakesOnlyModsTablesNotDependencies() {
        val toml = """
            modLoader="javafml"
            [[mods]] # the mod
            modId="cloth_config"
            version="15.0.140"
            [[dependencies.cloth_config]]
                modId="minecraft"
                mandatory=true
            [[mods]]
            modId = 'second'
        """.trimIndent()
        assertEquals(setOf("cloth_config", "second"), JarModIds.read(jar("META-INF/mods.toml" to toml)))
        assertEquals(setOf("cloth_config", "second"), JarModIds.read(jar("META-INF/neoforge.mods.toml" to toml)))
    }

    @Test
    fun nestedJarsOneLevelDeep() {
        val deeper = zip(mapOf("fabric.mod.json" to """{"id":"too-deep"}""".toByteArray()))
        val nested = zip(
            mapOf(
                "fabric.mod.json" to """{"id":"fabric-networking-api-v1"}""".toByteArray(),
                "META-INF/jars/deeper.jar" to deeper,
            ),
        )
        val f = File(tmp.root, "outer.jar").apply {
            writeBytes(zip(mapOf("fabric.mod.json" to """{"id":"fabric-api"}""".toByteArray(), "META-INF/jars/net.jar" to nested)))
        }
        assertEquals(setOf("fabric-api", "fabric-networking-api-v1"), JarModIds.read(f))
    }

    @Test
    fun brokenDescriptorsAndNonZipsGiveNoIds() {
        assertEquals(emptySet<String>(), JarModIds.read(jar("fabric.mod.json" to "{not json")))
        val notZip = File(tmp.root, "x.jar").apply { writeText("hello") }
        assertEquals(emptySet<String>(), JarModIds.read(notZip))
    }
}
