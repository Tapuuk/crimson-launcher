package com.phonelauncher.content.mods

import com.phonelauncher.content.modpack.AtlauncherFormat
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AtlauncherRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val repo by lazy { AtlauncherRepository(h.http, h.downloader, h.io) }

    @After fun close() = h.close()

    private val list = """{"error":false,"code":200,"data":[
        {"id":1,"name":"Old Quest","safeName":"OldQuest","type":"public","description":"Tech and magic",
         "versions":[{"version":"1.0","minecraft":"1.7.10","published":100}]},
        {"id":2,"name":"Donut Craft","safeName":"DonutCraft","type":"public","description":"A sweet survival pack",
         "versions":[{"version":"1.0.8","minecraft":"1.18.2","published":200},{"version":"1.0.9","minecraft":"1.18.2","published":300}]},
        {"id":3,"name":"Secret","safeName":"Secret","type":"private","versions":[{"version":"1","minecraft":"1.20.1","published":900}]},
        {"id":4,"name":"Empty","safeName":"Empty","type":"public","versions":[]},
        {"id":5,"name":"Bad Name","safeName":"../evil","type":"public","versions":[{"version":"1","minecraft":"1.20.1","published":950}]}
    ]}"""

    private fun routeList() = h.apis.route("api.atlauncher.com/v1/packs/full/public", list)

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun zipBytes(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test
    fun searchListsPublicPacksNewestFirstAndFiltersByWordsAndGameVersion() = runBlocking {
        routeList()
        val all = repo.search(ModSearchQuery("", ProjectType.MODPACK, null, null))
        assertEquals(listOf("Donut Craft", "Old Quest"), all.hits.map { it.title })
        assertEquals(2, all.totalHits)
        val donut = all.hits.first()
        assertEquals(ModSource.ATLAUNCHER, donut.source)
        assertEquals("DonutCraft", donut.projectId)
        assertEquals("https://cdn.atlcdn.net/images/packs/donutcraft.png", donut.iconUrl)

        assertEquals(listOf("Old Quest"), repo.search(ModSearchQuery("magic tech", ProjectType.MODPACK, null, null)).hits.map { it.title })
        assertEquals(listOf("Donut Craft"), repo.search(ModSearchQuery("", ProjectType.MODPACK, "1.18.2", null)).hits.map { it.title })
        assertTrue(repo.search(ModSearchQuery("", ProjectType.MOD, null, null)).hits.isEmpty())
        val second = repo.search(ModSearchQuery("", ProjectType.MODPACK, null, null, offset = 1, limit = 1))
        assertEquals(listOf("Old Quest"), second.hits.map { it.title })
        assertEquals("the list is fetched once", 1, h.apis.seen("api.atlauncher.com").size)
    }

    @Test
    fun versionsAreNewestFirstAndPointAtTheirConfigs() = runBlocking {
        routeList()
        val versions = repo.modpackVersions("DonutCraft")
        assertEquals(listOf("1.0.9", "1.0.8"), versions.map { it.versionId })
        assertEquals(listOf("1.18.2"), versions.first().gameVersions)
        assertEquals("https://download.nodecdn.net/containers/atl/packs/DonutCraft/versions/1.0.9/Configs.json", versions.first().downloadUrl)
        assertEquals("Donut Craft", versions.first().projectTitle)
    }

    @Test
    fun thePackFileHoldsTheConfigsTheConfigsZipAndUnpackedExtractsWithTheConfigsWinning() = runBlocking {
        routeList()
        val configsZip = zipBytes("config/a.cfg" to "from configs", "options.txt" to "fov:80")
        val extract = zipBytes("assets/readme.txt" to "from extract", "config/a.cfg" to "from extract")
        val modsExtract = zipBytes("inner/lib.jar" to "lib", "other.txt" to "skipped")
        val configs = """{"version":"1.0.9","minecraft":"1.18.2","extraField":"kept",
            "loader":{"type":"forge","choose":false,"metadata":{"version":"40.1.51"}},
            "configs":{"filesize":${configsZip.size},"sha1":"${sha1Hex(configsZip)}"},
            "mods":[
              {"name":"Assets","file":"assets.zip","url":"packs/DonutCraft/files/assets.zip","download":"server","md5":"${md5(extract)}","type":"extract","extractTo":"root","extractFolder":"/"},
              {"name":"Lib","file":"lib.zip","url":"packs/DonutCraft/files/lib.zip","download":"server","md5":"${md5(modsExtract)}","type":"extract","extractTo":"mods","extractFolder":"inner%s%"},
              {"name":"Off","file":"off.zip","url":"packs/DonutCraft/files/off.zip","download":"server","md5":"${"0".repeat(32)}","type":"extract","optional":true},
              {"name":"Lanterns","file":"lanterns.jar","url":"packs/DonutCraft/files/mods/lanterns.jar","download":"server","md5":"${"1".repeat(32)}","type":"mods"}
            ]}"""
        val base = "download.nodecdn.net/containers/atl/packs/DonutCraft"
        h.apis.route("$base/versions/1.0.9/Configs.json", configs)
        h.apis.route("$base/versions/1.0.9/Configs.zip", configsZip)
        h.apis.route("$base/files/assets.zip", extract)
        h.apis.route("$base/files/lib.zip", modsExtract)

        val version = repo.modpackVersions("DonutCraft").first()
        val dir = File(tmp.root, "incoming/pack").apply { mkdirs() }
        val file = repo.packFile(version, dir) { _, _ -> }

        assertEquals("DonutCraft-1.0.9.zip", file.name)
        assertFalse("the downloaded parts are gone", File(dir, "parts").exists())
        assertFalse("an optional extract the pack leaves off isn't fetched", h.apis.seen("download.nodecdn.net").any { it.path.endsWith("off.zip") })
        assertFalse("mods are left for the install", h.apis.seen("download.nodecdn.net").any { it.path.endsWith(".jar") })
        ZipFile(file).use { zip ->
            fun text(name: String) = zip.getInputStream(zip.getEntry(name) ?: error("no $name")).readBytes().decodeToString()
            val header = Json.parseToJsonElement(text(AtlauncherFormat.PACK_JSON)).jsonObject
            assertEquals("Donut Craft", header["name"]!!.jsonPrimitive.content)
            assertEquals("1.0.9", header["version"]!!.jsonPrimitive.content)
            assertEquals("https://cdn.atlcdn.net/images/packs/donutcraft.png", header["iconUrl"]!!.jsonPrimitive.content)
            assertEquals("the pack's own Configs.json is kept whole", "kept", header["configs"]!!.jsonObject["extraField"]!!.jsonPrimitive.content)
            assertEquals("from configs", text("overrides/config/a.cfg"))
            assertEquals("fov:80", text("overrides/options.txt"))
            assertEquals("from extract", text("overrides/assets/readme.txt"))
            assertEquals("lib", text("overrides/mods/lib.jar"))
            assertNull(zip.getEntry("overrides/mods/other.txt"))
        }
    }

    @Test
    fun aConfigsZipThatDoesNotMatchItsHashFailsThePackFile() = runBlocking {
        routeList()
        val base = "download.nodecdn.net/containers/atl/packs/DonutCraft/versions/1.0.9"
        h.apis.route("$base/Configs.json", """{"minecraft":"1.18.2","configs":{"sha1":"${"a".repeat(40)}"},"mods":[]}""")
        h.apis.route("$base/Configs.zip", zipBytes("config/a.cfg" to "x"))
        try {
            repo.packFile(repo.modpackVersions("DonutCraft").first(), File(tmp.root, "p").apply { mkdirs() }) { _, _ -> }
            fail("expected a hash mismatch")
        } catch (e: com.phonelauncher.core.model.HashMismatchException) {
            assertEquals("a".repeat(40), e.expected)
        }
    }
}
