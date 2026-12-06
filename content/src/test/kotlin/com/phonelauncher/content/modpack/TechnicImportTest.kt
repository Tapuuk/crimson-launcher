package com.phonelauncher.content.modpack

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.fixtureText
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TechnicImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    /** The version.json a Forge 1.7.10 universal jar carries: no inheritsFrom, the game version only in Forge's. */
    private val forge1710 = """{"id":"1.7.10-Forge10.13.4.1614-1.7.10","mainClass":"net.minecraft.launchwrapper.Launch",
        "libraries":[{"name":"net.minecraft:launchwrapper:1.12"},{"name":"net.minecraftforge:forge:1.7.10-10.13.4.1614-1.7.10"}]}"""

    private val fabric1201 = """{"id":"fabric-loader-0.15.11-1.20.1","inheritsFrom":"1.20.1",
        "libraries":[{"name":"net.fabricmc:intermediary:1.20.1"},{"name":"net.fabricmc:fabric-loader:0.15.11"}]}"""

    private val cfManifest = """{"manifestType":"minecraftModpack","manifestVersion":1,"name":"CF","minecraft":{"version":"1.21.1","modLoaders":[]},"files":[]}"""

    private fun jarOf(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        }
    }.toByteArray()

    private fun technicZip(name: String, bin: List<Pair<String, ByteArray>>, extra: List<Pair<String, ByteArray>> = emptyList()): File = zipOf(
        File(tmp.root, "$name.zip"),
        bin + listOf(
            "mods/a.jar" to "jar a".toByteArray(),
            "config/x.cfg" to "x=1".toByteArray(),
            "options.txt" to "fov:90".toByteArray(),
        ) + extra,
    )

    private fun incompressible(length: Int): String {
        val random = java.util.Random(1)
        return buildString { repeat(length) { append('a' + random.nextInt(26)) } }
    }

    private fun versionJson(json: String) = listOf(TechnicFormat.VERSION_JSON to json.toByteArray())

    private suspend fun inspect(pack: File): ModpackInspection {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        return h.importer(instances, FakeGameInstaller(instances)).inspect(pack, testDevice).toList().last()
    }

    private suspend fun ready(pack: File): ModpackPlan {
        val last = inspect(pack)
        assertTrue("expected Ready, got $last", last is ModpackInspection.Ready)
        return (last as ModpackInspection.Ready).plan
    }

    private suspend fun refused(pack: File) {
        val last = inspect(pack)
        assertTrue("expected Failed, got $last", last is ModpackInspection.Failed)
    }

    private suspend fun read(pack: File, limits: PackLimits = PackLimits()) = PackReader(limits).read(pack)

    @Test
    fun aForgeTechnicPackReadsItsVersionFromModpackJarAndInstallsTheRootFiles() = runTest {
        val pack = technicZip(
            "Tekkit Legends",
            listOf(TechnicFormat.MODPACK_JAR to jarOf("net/minecraftforge/Loader.class" to "x", "version.json" to forge1710)),
        )
        assertTrue(ModpackFiles.looksLikeModpack(pack))
        val plan = ready(pack)
        assertEquals("Tekkit Legends", plan.name)
        assertEquals("1.7.10", plan.minecraftVersion)
        assertEquals(Loader.FORGE, plan.loader)
        assertEquals("10.13.4.1614-1.7.10", plan.loaderVersion)
        assertEquals(listOf("mods/a.jar"), plan.entries.map { it.path })

        val last = h.importer(instances, FakeGameInstaller(instances)).install(plan, pack, emptySet(), InstanceSettings()).toList().last().progress
        assertNull(last.error, last.error)
        val inst = instances.state.value.values.single()
        assertEquals("technic:Tekkit Legends", inst.modpackSource)
        val game = h.paths.gameDir(inst.id)
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertEquals("x=1", File(game, "config/x.cfg").readText())
        assertEquals("fov:90", File(game, "options.txt").readText())
        assertFalse("bin/ is the pack's launcher files, not game files", File(game, "bin").exists())
        assertNull("not a managed pack", h.managedPacks().load(inst.id))
    }

    @Test
    fun anInstallerFailureDeletesTheInstance() = runTest {
        val pack = technicZip("Failing", versionJson(fabric1201))
        val plan = ready(pack)
        val events = h.importer(instances, FakeGameInstaller(instances, FakeGameInstaller.Behaviour.FAIL))
            .install(plan, pack, emptySet(), InstanceSettings()).toList()
        assertNull(events.last().instanceId)
        assertEquals("boom", events.last().progress.error)
        assertTrue(instances.state.value.isEmpty())
        assertFalse(h.paths.gameDir("Failing").exists())
    }

    @Test
    fun aFabricTechnicPackReadsBinVersionJson() = runTest {
        val plan = ready(technicZip("Fabric Pack", versionJson(fabric1201)))
        assertEquals("1.20.1", plan.minecraftVersion)
        assertEquals(Loader.FABRIC, plan.loader)
        assertEquals("0.15.11", plan.loaderVersion)
    }

    @Test
    fun neoForgeIsFoundByFancyModLoaderAndItsVersionArgument() = runTest {
        val t = (read(technicZip("Neo", versionJson(fixtureText("neoforge/version.json")))) as PackContents.Technic).instance
        assertEquals(Loader.NEOFORGE, t.loader)
        assertEquals("21.1.267", t.loaderVersion)
        assertEquals("1.21.1", t.minecraftVersion)
    }

    @Test
    fun neoForgeForMinecraft1201KeepsOnlyItsOwnVersion() = runTest {
        val json = """{"id":"1.20.1-forge-47.1.106","mainClass":"cpw.mods.bootstraplauncher.BootstrapLauncher",
            "libraries":[{"name":"net.neoforged:forge:1.20.1-47.1.106:universal"}]}"""
        val t = (read(technicZip("Neo 1.20.1", versionJson(json))) as PackContents.Technic).instance
        assertEquals(Loader.NEOFORGE, t.loader)
        assertEquals("1.20.1", t.minecraftVersion)
        assertEquals("47.1.106", t.loaderVersion)
    }

    @Test
    fun modernForgeWithInheritsFromAndAClientClassifier() = runTest {
        val jar = jarOf("version.json" to fixtureText("forge/version.json"))
        val t = (read(technicZip("Forge 1.21.1", listOf(TechnicFormat.MODPACK_JAR to jar))) as PackContents.Technic).instance
        assertEquals(Loader.FORGE, t.loader)
        assertEquals("1.21.1", t.minecraftVersion)
        assertEquals("52.1.2", t.loaderVersion)
    }

    @Test
    fun quiltAndTheOldMinecraftForgeArtifact() = runTest {
        val quilt = """{"inheritsFrom":"1.21.1","libraries":[{"name":"org.quiltmc:quilt-loader:0.26.0"}]}"""
        val q = (read(technicZip("Quilt", versionJson(quilt))) as PackContents.Technic).instance
        assertEquals(Loader.QUILT to "0.26.0", q.loader to q.loaderVersion)

        val old = """{"id":"1.6.4-Forge9.11.1.965","inheritsFrom":"1.6.4","libraries":[{"name":"net.minecraftforge:minecraftforge:9.11.1.965"}]}"""
        val f = (read(technicZip("Old Forge", versionJson(old))) as PackContents.Technic).instance
        assertEquals(Triple(Loader.FORGE, "1.6.4", "9.11.1.965"), Triple(f.loader, f.minecraftVersion, f.loaderVersion))
    }

    @Test
    fun aForgeJarFromThe16EraIsReadFromItsBuildProperties() = runTest {
        val jar = jarOf(
            "fmlversion.properties" to "fmlbuild.major.number=6\nfmlbuild.mcversion=1.6.4\n",
            "forgeversion.properties" to "forge.major.number=9\nforge.minor.number=11\nforge.revision.number=1\nforge.build.number=965\n",
        )
        val t = (read(technicZip("Forge 1.6.4", listOf(TechnicFormat.MODPACK_JAR to jar))) as PackContents.Technic).instance
        assertEquals(Triple(Loader.FORGE, "1.6.4", "9.11.1.965"), Triple(t.loader, t.minecraftVersion, t.loaderVersion))
    }

    @Test
    fun modpackJarWinsOverBinVersionJson() = runTest {
        val pack = technicZip(
            "Both",
            listOf(TechnicFormat.MODPACK_JAR to jarOf("version.json" to forge1710), TechnicFormat.VERSION_JSON to fabric1201.toByteArray()),
        )
        assertEquals(Loader.FORGE, (read(pack) as PackContents.Technic).instance.loader)
    }

    @Test
    fun vanillaNeedsTheVanillaMainClassAndAPlainVersion() = runTest {
        val vanilla = (read(technicZip("Vanilla", versionJson("""{"id":"1.12.2","mainClass":"net.minecraft.client.main.Main","libraries":[]}"""))) as PackContents.Technic).instance
        assertEquals(Loader.VANILLA to "1.12.2", vanilla.loader to vanilla.minecraftVersion)
        refused(technicZip("Unknown Loader", versionJson("""{"id":"1.12.2","mainClass":"net.minecraft.launchwrapper.Launch","libraries":[]}""")))
        refused(technicZip("Odd Id", versionJson("""{"id":"Tekkit-1.2","mainClass":"net.minecraft.client.main.Main","libraries":[]}""")))
    }

    @Test
    fun badVersionFilesAreRefused() = runTest {
        refused(technicZip("Malformed", versionJson("""{"inheritsFrom":"1.21.1","libraries":{}}""")))
        refused(technicZip("Not Json", versionJson("not json")))
        refused(technicZip("Old Pack", listOf(TechnicFormat.MODPACK_JAR to jarOf("fmlversion.properties" to "fmlbuild.mcversion=1.6.4"))))
        refused(technicZip("Bare Jar", listOf(TechnicFormat.MODPACK_JAR to jarOf("a.class" to "x"))))
    }

    @Test
    fun aModpackJarOverTheCapIsRefused() = runTest {
        val pack = technicZip("Big", listOf(TechnicFormat.MODPACK_JAR to jarOf("version.json" to forge1710, "pad" to incompressible(8192))))
        try {
            read(pack, PackLimits(maxNestedJarBytes = 1024))
            fail("read a jar over the cap")
        } catch (_: ModpackTooBigException) {
        }
    }

    @Test
    fun rootEntriesThatLeaveTheGameFolderAreRefused() = runTest {
        refused(technicZip("Dot Dot", versionJson(fabric1201), listOf("../x" to "x".toByteArray())))
        refused(technicZip("Absolute", versionJson(fabric1201), listOf("/x" to "x".toByteArray())))
        refused(technicZip("Mac Dot Dot", versionJson(fabric1201), listOf("__MACOSX/../../x" to "x".toByteArray())))
    }

    @Test
    fun binAndZipJunkAreSkippedButBinxIsKept() = runTest {
        val pack = technicZip(
            "Junk",
            versionJson(fabric1201) + listOf(TechnicFormat.MODPACK_JAR to jarOf("version.json" to fabric1201), "bin/natives/x.so" to "so".toByteArray()),
            listOf(
                "binx/keep.txt" to "keep".toByteArray(),
                "__MACOSX/mods/._a.jar" to "mac".toByteArray(),
                ".DS_Store" to "ds".toByteArray(),
                "config/Thumbs.db" to "thumbs".toByteArray(),
            ),
        )
        val overrides = read(pack).overrides.keys
        assertEquals(setOf("mods/a.jar", "config/x.cfg", "options.txt", "binx/keep.txt"), overrides)
    }

    @Test
    fun detectionOrderFollowsPrism() = runTest {
        val prism = zipOf(
            File(tmp.root, "prism.zip"),
            listOf(
                "instance.cfg" to "name=Prism\n".toByteArray(),
                "mmc-pack.json" to """{"components":[{"uid":"net.minecraft","version":"1.21.1"}]}""".toByteArray(),
                TechnicFormat.VERSION_JSON to fabric1201.toByteArray(),
            ),
        )
        assertTrue(read(prism) is PackContents.Prism)

        val multiMc = zipOf(
            File(tmp.root, "multimc.zip"),
            listOf(
                "Pack/instance.cfg" to "name=MultiMC\n".toByteArray(),
                "Pack/mmc-pack.json" to """{"components":[{"uid":"net.minecraft","version":"1.21.1"}]}""".toByteArray(),
                TechnicFormat.VERSION_JSON to fabric1201.toByteArray(),
            ),
        )
        assertTrue(read(multiMc) is PackContents.Prism)

        val curseForge = zipOf(
            File(tmp.root, "cf.zip"),
            listOf("manifest.json" to cfManifest.toByteArray(), "overrides/bin/version.json" to fabric1201.toByteArray()),
        )
        try {
            read(curseForge)
            fail("a CurseForge zip is refused, even with bin/ inside")
        } catch (e: CurseForgeUnsupportedException) {
            assertEquals(CURSEFORGE_UNSUPPORTED_TEXT, e.fallbackText)
        }

        val technicFromCurseForge = technicZip("From CF", versionJson(fabric1201), listOf("manifest.json" to cfManifest.toByteArray()))
        assertTrue(read(technicFromCurseForge) is PackContents.Technic)
    }

    @Test
    fun aLocalTechnicZipIsReadyWhenModrinthIsUnreachable() = runTest {
        val pack = technicZip("Offline", versionJson(fabric1201))
        h.apis.close()
        val plan = ready(pack)
        assertEquals(listOf("mods/a.jar"), plan.entries.map { it.path })
        assertEquals(com.phonelauncher.core.model.ModSource.LOCAL, plan.entries.single().meta.source)
    }

    @Test
    fun solderZipsWithWindowsSeparatorsMergeWithForwardSlashes() {
        val first = zipOf(File(tmp.root, "one.zip"), listOf("mods\\a.jar" to "old a".toByteArray(), "config\\x.cfg" to "x=1".toByteArray()))
        val second = zipOf(File(tmp.root, "two.zip"), listOf("mods/a.jar" to "new a".toByteArray()))
        val target = File(tmp.root, "merged.zip")
        TechnicFormat.merge(target, listOf(first, second))
        val merged = java.util.zip.ZipFile(target).use { z -> z.entries().toList().associate { it.name to z.getInputStream(it).readBytes().decodeToString() } }
        assertEquals(mapOf("config/x.cfg" to "x=1", "mods/a.jar" to "new a"), merged)
    }
}
