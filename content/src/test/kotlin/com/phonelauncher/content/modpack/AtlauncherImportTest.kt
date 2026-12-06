package com.phonelauncher.content.modpack

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class AtlauncherImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private val lanterns = "lanterns jar".toByteArray()
    private val library = "library jar".toByteArray()
    private val textures = "texture zip".toByteArray()

    private fun mod(name: String, file: String, type: String = "mods", download: String = "server", md5: String? = null, extra: String = "") =
        """{"name":"$name","version":"1","file":"$file","url":"${if (download == "server") "packs/Donut/files/$file" else "https://example.com/$file"}",
            "download":"$download",${md5?.let { "\"md5\":\"$it\"," } ?: ""}"filesize":12,"type":"$type"$extra}"""

    private val donutMods = listOf(
        mod("Lanterns", "lanterns.jar", md5 = md5(lanterns)),
        mod("Library", "library.jar", type = "dependency", md5 = md5(library)),
        mod("Textures", "textures.zip", type = "resourcepack", md5 = md5(textures)),
        mod("Server Tool", "server.jar", md5 = "0".repeat(32), extra = ",\"client\":false"),
        mod("Forge", "forge-1.18.2-40.1.51-universal.jar", type = "forge", md5 = "0".repeat(32)),
        mod("Map Mod", "map.jar", download = "browser"),
        mod("Journey", "journey.jar", download = "direct", md5 = "2".repeat(32)),
        mod("Extra Off", "extra-off.jar", md5 = "3".repeat(32), extra = ",\"optional\":true,\"selected\":false"),
        mod("Extra On", "extra-on.jar", md5 = "4".repeat(32), extra = ",\"optional\":true,\"selected\":true"),
    )

    private fun packFile(configs: String, overrides: List<Pair<String, ByteArray>> = emptyList(), name: String = "Donut Craft"): File {
        val header = """{"name":"$name","safeName":"Donut","version":"1.0.9","iconUrl":"https://cdn.atlcdn.net/images/packs/donut.png","configs":$configs}"""
        return zipOf(
            File(tmp.root, "Donut-1.0.9.zip"),
            listOf(AtlauncherFormat.PACK_JSON to header.toByteArray()) + overrides.map { (p, b) -> AtlauncherFormat.OVERRIDES + p to b },
        )
    }

    private fun donut() = packFile(
        """{"version":"1.0.9","minecraft":"1.18.2","loader":{"type":"forge","choose":false,"metadata":{"version":"40.1.51"}},"mods":[${donutMods.joinToString(",")}]}""",
        overrides = listOf("config/a.cfg" to "a=1".toByteArray(), "mods/bundled.jar" to "bundled".toByteArray()),
    )

    private suspend fun inspect(pack: File): ModpackInspection {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        return h.importer(instances, FakeGameInstaller(instances)).inspect(pack, testDevice).toList().last()
    }

    private suspend fun ready(pack: File): ModpackPlan {
        val last = inspect(pack)
        assertTrue("expected Ready, got $last", last is ModpackInspection.Ready)
        return (last as ModpackInspection.Ready).plan
    }

    @Test
    fun aPackVersionPlansItsFilesByTypeWithTheirMd5AndLeavesOutWhatItCannotFetch() = runTest {
        val plan = ready(donut())
        assertEquals("Donut Craft", plan.name)
        assertEquals("1.0.9", plan.version)
        assertEquals("1.18.2", plan.minecraftVersion)
        assertEquals(Loader.FORGE, plan.loader)
        assertEquals("40.1.51", plan.loaderVersion)
        assertEquals("https://cdn.atlcdn.net/images/packs/donut.png", plan.iconUrl)
        assertEquals(2, plan.overrideFiles)

        val byPath = plan.entries.associateBy { it.path }
        assertEquals(
            setOf(
                "mods/lanterns.jar", "mods/1.18.2/library.jar", "resourcepacks/textures.zip", "mods/map.jar", "mods/journey.jar",
                "mods/extra-off.jar", "mods/extra-on.jar", "mods/bundled.jar",
            ),
            byPath.keys,
        )
        val lanternsEntry = byPath.getValue("mods/lanterns.jar")
        assertEquals("https://download.nodecdn.net/containers/atl/packs/Donut/files/lanterns.jar", lanternsEntry.meta.downloadUrl)
        assertEquals(md5(lanterns), lanternsEntry.meta.md5)
        assertEquals(setOf(Loader.FORGE), lanternsEntry.meta.loaders)
        assertEquals(ProjectType.RESOURCEPACK, byPath.getValue("resourcepacks/textures.zip").meta.projectType)

        assertTrue("a browser download", byPath.getValue("mods/map.jar").blocked)
        assertTrue("a host the guard doesn't allow", byPath.getValue("mods/journey.jar").blocked)
        assertEquals("https://example.com/map.jar", byPath.getValue("mods/map.jar").meta.browserUrl)
        assertEquals("https://example.com/journey.jar", byPath.getValue("mods/journey.jar").meta.browserUrl)
        assertNull("a file the launcher downloads itself needs no browser", byPath.getValue("mods/lanterns.jar").meta.browserUrl)
        assertEquals(DefaultModpackImporter.OFF_SITE_CODE, byPath.getValue("mods/map.jar").verdict.reasons.single().code)
        assertEquals("the zip's own jar comes from the zip", "bundled".length.toLong(), byPath.getValue("mods/bundled.jar").meta.sizeBytes)

        assertEquals(setOf("mods/extra-off.jar"), plan.defaultSkip())
        assertTrue(byPath.getValue("mods/extra-on.jar").optional)
    }

    @Test
    fun installDownloadsCheckedByMd5AndCopiesTheOverrides() = runTest {
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/lanterns.jar", lanterns)
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/library.jar", library)
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/textures.zip", textures)
        h.apis.route("cdn.atlcdn.net/images/packs/donut.png", "png")
        val pack = donut()
        val plan = ready(pack)
        val skip = plan.defaultSkip() + "mods/extra-on.jar"

        val last = h.importer(instances, FakeGameInstaller(instances)).install(plan, pack, skip, InstanceSettings()).toList().last().progress
        assertNull(last.error, last.error)
        val inst = instances.state.value.values.single()
        assertEquals("atlauncher:Donut Craft@1.0.9", inst.modpackSource)
        assertEquals(Loader.FORGE, inst.loader)
        val game = h.paths.gameDir(inst.id)
        assertEquals("lanterns jar", File(game, "mods/lanterns.jar").readText())
        assertEquals("library jar", File(game, "mods/1.18.2/library.jar").readText())
        assertEquals("texture zip", File(game, "resourcepacks/textures.zip").readText())
        assertEquals("a=1", File(game, "config/a.cfg").readText())
        assertEquals("bundled", File(game, "mods/bundled.jar").readText())
        assertFalse(File(game, "mods/map.jar").exists())
        val md5s = h.downloader.requests.filter { it.url.contains("nodecdn") }.associate { it.url.substringAfterLast('/') to it.md5 }
        assertEquals(md5(lanterns), md5s["lanterns.jar"])
    }

    @Test
    fun aFileThatDoesNotMatchItsMd5FailsTheInstall() = runTest {
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/lanterns.jar", "tampered")
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/library.jar", library)
        h.apis.route("download.nodecdn.net/containers/atl/packs/Donut/files/textures.zip", textures)
        val pack = donut()
        val plan = ready(pack)
        val last = h.importer(instances, FakeGameInstaller(instances)).install(plan, pack, plan.defaultSkip(), InstanceSettings()).toList().last()
        assertTrue(last.progress.error != null)
        assertTrue("the instance is deleted", instances.state.value.isEmpty())
    }

    @Test
    fun anOldPackWithoutALoaderGetsForgeFromItsForgeFile() = runTest {
        val plan = ready(
            packFile(
                """{"minecraft":"1.7.10","mods":[${mod("Forge", "forge-1.7.10-10.13.4.1614-1.7.10-universal.jar", type = "forge", md5 = "0".repeat(32))},
                    ${mod("Old", "old.jar", md5 = md5(lanterns))}]}""",
            ),
        )
        assertEquals(Loader.FORGE, plan.loader)
        assertEquals("10.13.4.1614-1.7.10", plan.loaderVersion)
        assertEquals(listOf("mods/old.jar"), plan.entries.map { it.path })

        val older = ready(packFile("""{"minecraft":"1.6.4","mods":[${mod("Forge", "minecraftforge-universal-1.6.4-9.11.1.965.jar", type = "forge", md5 = "0".repeat(32))}]}"""))
        assertEquals("9.11.1.965", older.loaderVersion)

        val fabric = ready(packFile("""{"minecraft":"1.16.4","loader":{"type":"fabric","metadata":{"minecraft":"1.16.4","loader":"0.11.3"}},"mods":[]}"""))
        assertEquals(Loader.FABRIC, fabric.loader)
        assertEquals("0.11.3", fabric.loaderVersion)
    }

    @Test
    fun aPackThatPatchesTheGameJarOrUsesAnUnknownLoaderIsRefused() = runTest {
        val jar = inspect(packFile("""{"minecraft":"1.5.1","mods":[${mod("Patch", "patch.zip", type = "jar", md5 = "0".repeat(32))}]}"""))
        assertTrue("$jar", jar is ModpackInspection.Failed)
        val loader = inspect(packFile("""{"minecraft":"1.20.1","loader":{"type":"liteloader","metadata":{"version":"1"}},"mods":[]}"""))
        assertTrue("$loader", loader is ModpackInspection.Failed)
    }

    @Test
    fun aFileNameWithAPathIsRefused() = runTest {
        val last = inspect(packFile("""{"minecraft":"1.18.2","mods":[${mod("Evil", "../evil.jar", md5 = "0".repeat(32))}]}"""))
        assertTrue("$last", last is ModpackInspection.Failed)
    }

    @Test
    fun configZipsWithWindowsSeparatorsAreWrittenWithForwardSlashes() {
        val configs = zipOf(File(tmp.root, "configs.zip"), listOf("config\\x.cfg" to "x=1".toByteArray(), "config\\" to ByteArray(0)))
        val target = File(tmp.root, "pack.zip")
        AtlauncherFormat.write(target, "{}".toByteArray(), configs, emptyList())
        val names = java.util.zip.ZipFile(target).use { z -> z.entries().toList().map { it.name } }
        assertEquals(listOf(AtlauncherFormat.PACK_JSON, AtlauncherFormat.OVERRIDES + "config/x.cfg"), names)
    }
}
