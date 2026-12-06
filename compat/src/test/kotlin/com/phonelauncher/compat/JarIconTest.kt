package com.phonelauncher.compat

import com.phonelauncher.compat.scan.Descriptors
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class JarIconTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scanner = JarScanner(ScanClock { System.nanoTime() })

    private fun jar(name: String, vararg entries: Pair<String, ByteArray>): File = tmp.newFile(name).apply {
        ZipOutputStream(outputStream()).use { z ->
            for ((path, bytes) in entries) {
                z.putNextEntry(ZipEntry(path))
                if (!path.endsWith("/")) z.write(bytes)
                z.closeEntry()
            }
        }
    }

    @Test
    fun `fabric icon parses string and size map up to 128`() {
        val str = Descriptors.fabric("""{"id":"a","version":"1","icon":"assets/a/icon.png"}""")!!
        assertEquals("assets/a/icon.png", str.iconPath)

        val sized = Descriptors.fabric(
            """{"id":"a","version":"1","icon":{"16":"a16.png","64":"a64.png","128":"a128.png","256":"a256.png"}}""",
        )!!
        assertEquals("a128.png", sized.iconPath)

        val under128 = Descriptors.fabric(
            """{"id":"a","version":"1","icon":{"16":"a16.png","48":"a48.png","256":"a256.png"}}""",
        )!!
        assertEquals("a48.png", under128.iconPath)

        val missing = Descriptors.fabric("""{"id":"a","version":"1"}""")!!
        assertNull(missing.iconPath)

        val blank = Descriptors.fabric("""{"id":"a","version":"1","icon":"  "}""")!!
        assertNull(blank.iconPath)
    }

    @Test
    fun `quilt icon parses string, size map and missing`() {
        val str = Descriptors.quilt(
            """{"schema_version":1,"quilt_loader":{"id":"q","version":"1","metadata":{"icon":"assets/q/icon.png"}}}""",
        )!!
        assertEquals("assets/q/icon.png", str.iconPath)

        val sized = Descriptors.quilt(
            """{"schema_version":1,"quilt_loader":{"id":"q","version":"1","metadata":{"icon":{"32":"q32.png","128":"q128.png","512":"q512.png"}}}}""",
        )!!
        assertEquals("q128.png", sized.iconPath)

        val missing = Descriptors.quilt(
            """{"schema_version":1,"quilt_loader":{"id":"q","version":"1","metadata":{"name":"Q"}}}""",
        )!!
        assertNull(missing.iconPath)
    }

    @Test
    fun `mods toml and neoforge mods toml parse logoFile`() {
        val forge = Descriptors.modsToml(
            """
            modLoader="javafml"
            [[mods]]
            modId="example"
            version="1.0"
            logoFile="assets/example/logo.png"
            """.trimIndent(),
            neoforgeFile = false,
            implementationVersion = null,
        )!!
        assertEquals("assets/example/logo.png", forge.iconPath)

        val neoforge = Descriptors.modsToml(
            """
            modLoader="javafml"
            logoFile="top-logo.png"
            [[mods]]
            modId="neo"
            version="1.0"
            """.trimIndent(),
            neoforgeFile = true,
            implementationVersion = null,
        )!!
        assertEquals("top-logo.png", neoforge.iconPath)

        val missing = Descriptors.modsToml(
            """
            [[mods]]
            modId="none"
            logoFile=""
            """.trimIndent(),
            neoforgeFile = false,
            implementationVersion = null,
        )!!
        assertNull(missing.iconPath)
    }

    @Test
    fun `mcmod info parses logoFile in array and modList forms`() {
        val array = Descriptors.legacyForge("""[{"modid":"old","version":"1.0","logoFile":"/assets/old/logo.png"}]""")!!
        assertEquals("/assets/old/logo.png", array.iconPath)

        val obj = Descriptors.legacyForge("""{"modList":[{"modid":"old","version":"1.0","logoFile":"logo.png"}]}""")!!
        assertEquals("logo.png", obj.iconPath)

        val missing = Descriptors.legacyForge("""[{"modid":"old","version":"1.0","logoFile":""}]""")!!
        assertNull(missing.iconPath)
    }

    @Test
    fun `readIcon extracts icon bytes from all four mod formats`() {
        val fabricBytes = byteArrayOf(1, 2, 3, 4)
        val fabricJar = jar(
            "fabric.jar",
            "fabric.mod.json" to """{"id":"f","version":"1","icon":{"32":"small.png","128":"assets/f/icon.png","256":"huge.png"}}""".toByteArray(),
            "small.png" to byteArrayOf(9),
            "assets/f/icon.png" to fabricBytes,
            "huge.png" to byteArrayOf(8),
        )
        assertArrayEquals(fabricBytes, scanner.readIcon(fabricJar))

        val quiltBytes = byteArrayOf(5, 6, 7)
        val quiltJar = jar(
            "quilt.jar",
            "quilt.mod.json" to """{"schema_version":1,"quilt_loader":{"id":"q","version":"1","metadata":{"icon":"/assets/q/icon.png"}}}""".toByteArray(),
            "assets/q/icon.png" to quiltBytes,
        )
        assertArrayEquals(quiltBytes, scanner.readIcon(quiltJar))

        val forgeBytes = byteArrayOf(10, 11, 12)
        val forgeJar = jar(
            "forge.jar",
            "META-INF/mods.toml" to """[[mods]]\nmodId="m"\nlogoFile="./assets/m/logo.png"""".replace("\\n", "\n").toByteArray(),
            "assets/m/logo.png" to forgeBytes,
        )
        assertArrayEquals(forgeBytes, scanner.readIcon(forgeJar))

        val neoBytes = byteArrayOf(20, 21)
        val neoJar = jar(
            "neoforge.jar",
            "META-INF/neoforge.mods.toml" to """[[mods]]\nmodId="n"\nlogoFile="neo.png"""".replace("\\n", "\n").toByteArray(),
            "neo.png" to neoBytes,
        )
        assertArrayEquals(neoBytes, scanner.readIcon(neoJar))

        val legacyBytes = byteArrayOf(30, 31, 32)
        val legacyJar = jar(
            "legacy.jar",
            "mcmod.info" to """[{"modid":"old","logoFile":"old.png"}]""".toByteArray(),
            "old.png" to legacyBytes,
        )
        assertArrayEquals(legacyBytes, scanner.readIcon(legacyJar))
    }

    @Test
    fun `readIcon returns null for missing icon, bad paths and invalid jars`() {
        val noIcon = jar("no-icon.jar", "fabric.mod.json" to """{"id":"a","version":"1"}""".toByteArray())
        assertNull(scanner.readIcon(noIcon))

        val missingEntry = jar("missing-entry.jar", "fabric.mod.json" to """{"id":"a","version":"1","icon":"assets/a/missing.png"}""".toByteArray())
        assertNull(scanner.readIcon(missingEntry))

        val traversal = jar(
            "traversal.jar",
            "fabric.mod.json" to """{"id":"a","version":"1","icon":"../secret.png"}""".toByteArray(),
            "secret.png" to byteArrayOf(1, 2, 3),
        )
        assertNull(scanner.readIcon(traversal))

        val backslash = jar(
            "backslash.jar",
            "META-INF/mods.toml" to """[[mods]]\nmodId="a"\nlogoFile="assets\\a\\logo.png"""".replace("\\n", "\n").toByteArray(),
            "assets/a/logo.png" to byteArrayOf(1, 2, 3),
        )
        assertNull(scanner.readIcon(backslash))

        val dirEntry = jar(
            "dir-entry.jar",
            "mcmod.info" to """[{"modid":"a","logoFile":"assets/a"}]""".toByteArray(),
            "assets/a/" to byteArrayOf(),
        )
        assertNull(scanner.readIcon(dirEntry))

        val notAZip = tmp.newFile("bad.jar").apply { writeText("not a zip") }
        assertNull(scanner.readIcon(notAZip))
        assertNull(scanner.readIcon(File(tmp.root, "does-not-exist.jar")))
    }
}
