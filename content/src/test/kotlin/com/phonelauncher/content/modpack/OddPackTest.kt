package com.phonelauncher.content.modpack

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.ModpackInspection
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OddPackTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private val index = """{"formatVersion":1,"game":"minecraft","name":"P","versionId":"1","files":[],"dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}"""
    private val manifest = """{"minecraft":{"version":"1.21.1","modLoaders":[{"id":"fabric-0.16.9","primary":true}]},"manifestType":"minecraftModpack","manifestVersion":1,"name":"CF","version":"1","files":[],"overrides":"overrides"}"""
    private val fabric = """{"formatVersion":1,"components":[{"uid":"net.minecraft","version":"1.21.1"},{"uid":"net.fabricmc.fabric-loader","version":"0.16.9"}]}"""

    private fun zip(name: String, vararg entries: Pair<String, String>) = zipOf(File(tmp.root, name), entries.map { it.first to it.second.toByteArray() })

    private suspend fun read(file: File) = PackReader().read(file)

    private suspend fun installed(file: File): File {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val ready = importer.inspect(file, testDevice).toList().last()
        assertTrue("$ready", ready is ModpackInspection.Ready)
        val plan = (ready as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, file, emptySet(), InstanceSettings()).toList().last().progress.error)
        return h.paths.gameDir(instances.state.value.values.single().id)
    }

    @Test
    fun mrpackInsideATopFolder() = runTest {
        val c = read(zip("a.mrpack", "P/modrinth.index.json" to index, "P/overrides/config/x.toml" to "x"))
        assertEquals(setOf("config/x.toml"), c.overrides.keys)
    }

    @Test
    fun windowsBackslashOverridePaths() = runTest {
        val c = read(zip("b.mrpack", "modrinth.index.json" to index, "overrides\\config\\x.toml" to "x"))
        assertEquals(setOf("config/x.toml"), c.overrides.keys)
    }

    @Test
    fun windowsBackslashPrismZip() = runTest {
        val c = read(zip("b.zip", "Pack\\instance.cfg" to "name=Pack\r\n", "Pack\\mmc-pack.json" to fabric, "Pack\\.minecraft\\config\\x.toml" to "x"))
        assertEquals(setOf("config/x.toml"), c.overrides.keys)
    }

    @Test
    fun crlfInstanceCfg() = runTest {
        val c = read(zip("c.zip", "instance.cfg" to "[General]\r\nname=\"Café Пак\"\r\nOverrideMemory=true\r\nMaxMemAlloc=2048\r\n", "mmc-pack.json" to fabric))
        val p = (c as PackContents.Prism).instance
        assertEquals("Café Пак", p.name)
        assertEquals(2048, p.settings.heapMbOverride)
    }

    @Test
    fun nonUtf8EntryNamesFromAnOldWindowsZipper() = runTest {
        val file = File(tmp.root, "d.mrpack")
        ZipOutputStream(file.outputStream(), Charset.forName("Cp437")).use { z ->
            z.putNextEntry(ZipEntry("modrinth.index.json")); z.write(index.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("overrides/config/café.txt")); z.write("x".toByteArray()); z.closeEntry()
        }
        assertEquals(setOf("config/café.txt"), read(file).overrides.keys)
    }

    @Test
    fun zeroByteFilesInstall() = runTest {
        val game = installed(zip("e.mrpack", "modrinth.index.json" to index, "overrides/config/empty.txt" to "", "overrides/mods/empty.jar" to ""))
        assertEquals(0L, File(game, "config/empty.txt").length())
    }

    @Test
    fun overrideJarAlsoInFilesInstallsOnce() = runTest {
        val jar = "override jar".toByteArray()
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest("download".toByteArray()).joinToString("") { "%02x".format(it) }
        val sha512 = java.security.MessageDigest.getInstance("SHA-512").digest("download".toByteArray()).joinToString("") { "%02x".format(it) }
        h.apis.route("cdn.modrinth.com/data/p/x.jar", "download".toByteArray())
        val idx = """{"formatVersion":1,"game":"minecraft","name":"P","versionId":"1","dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"},
            "files":[{"path":"mods/x.jar","hashes":{"sha1":"$sha1","sha512":"$sha512"},"downloads":["https://cdn.modrinth.com/data/p/x.jar"],"fileSize":8}]}"""
        val file = zipOf(File(tmp.root, "f.mrpack"), listOf("modrinth.index.json" to idx.toByteArray(), "overrides/mods/x.jar" to jar))
        val game = installed(file)
        assertEquals(listOf("x.jar"), File(game, "mods").list()!!.filter { it.endsWith(".jar") })
        assertEquals("override jar", File(game, "mods/x.jar").readText())
    }

    @Test
    fun aBackslashPathOutOfTheGameFolderIsStillRefused() = runTest {
        val file = zip("g.mrpack", "modrinth.index.json" to index, "overrides\\..\\..\\evil.txt" to "x")
        val error = runCatching { read(file) }.exceptionOrNull()
        assertTrue("$error", error is com.phonelauncher.content.install.UnsafePathException)
    }

    @Test
    fun technicZipInsideATopFolder() = runTest {
        val version = """{"id":"1.12.2","mainClass":"net.minecraft.launchwrapper.Launch","libraries":[{"name":"net.minecraftforge:forge:1.12.2-14.23.5.2860"}]}"""
        val c = read(zip("Tekkit.zip", "Tekkit/bin/version.json" to version, "Tekkit/config/x.cfg" to "x", "__MACOSX/Tekkit/._x.cfg" to "junk"))
        assertEquals("14.23.5.2860", (c as PackContents.Technic).instance.loaderVersion)
        assertEquals(setOf("config/x.cfg"), c.overrides.keys)
    }

    @Test
    fun incomingFilesRecogniseTheseZipsToo() {
        assertTrue(ModpackFiles.looksLikeModpack(zip("h.zip", "CF/manifest.json" to manifest)))
        assertTrue(ModpackFiles.looksLikeModpack(zip("i.zip", "Pack\\instance.cfg" to "name=P", "Pack\\mmc-pack.json" to fabric)))
    }
}
