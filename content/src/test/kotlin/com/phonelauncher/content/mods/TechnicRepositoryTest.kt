package com.phonelauncher.content.mods

import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class TechnicRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val repo by lazy { TechnicRepository(h.http, h.downloader, h.io) }

    @After fun close() = h.close()

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun zipBytes(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun routeBuild() = h.apis.route("api.technicpack.net/launcher/version/stable4", """{"build":1182,"url":{}}""")

    private fun info(slug: String, solder: String? = null, url: String? = null) = h.apis.route(
        "api.technicpack.net/modpack/$slug",
        """{"id":1,"name":"$slug","displayName":"The $slug Pack","user":"sct","url":${url?.let { "\"$it\"" } ?: "null"},
            "platformUrl":"https://www.technicpack.net/modpack/$slug.1","minecraft":"1.12.2","installs":1234,"description":"About it",
            "version":"2.0","icon":{"url":"https://cdn.technicpack.net/platform2/pack-icons/1.png"},"solder":${solder?.let { "\"$it\"" } ?: "null"}}""",
    )

    private fun query(path: String, name: String) =
        h.apis.seen("api.technicpack.net").last { it.path == path }.let { "http://x${it.path}?${it.query}".toHttpUrl().queryParameter(name) }

    @Test
    fun anEmptySearchListsTrendingPacksAndTextSearchesWithTheLauncherBuild() = runBlocking {
        routeBuild()
        h.apis.route("api.technicpack.net/trending", """{"modpacks":[{"id":"1","name":"Tekkit","slug":"tekkitmain","iconUrl":"https://cdn.technicpack.net/a.png"},{"id":"2","name":"Bad","slug":"../x"}]}""")
        h.apis.route("api.technicpack.net/search", """{"modpacks":[{"id":"3","name":"Hexxit","slug":"hexxit"}]}""")

        val trending = repo.search(ModSearchQuery("", ProjectType.MODPACK, null, null))
        assertEquals(listOf("Tekkit"), trending.hits.map { it.title })
        assertEquals(ModSource.TECHNIC, trending.hits.single().source)
        assertEquals("1182", query("/trending", "build"))

        val found = repo.search(ModSearchQuery("hex", ProjectType.MODPACK, null, null))
        assertEquals(listOf("hexxit"), found.hits.map { it.projectId })
        assertEquals("hex", query("/search", "q"))
        assertEquals("the build is fetched once", 1, h.apis.seen("api.technicpack.net").count { it.path.endsWith("stable4") })
        assertTrue("one page only", repo.search(ModSearchQuery("hex", ProjectType.MODPACK, null, null, offset = 1)).hits.isEmpty())
    }

    @Test
    fun theProjectComesFromThePackPage() = runBlocking {
        routeBuild()
        info("tekkit")
        val p = repo.project("tekkit")
        assertEquals("The tekkit Pack", p.title)
        assertEquals("sct", p.author)
        assertEquals(1234, p.downloads)
        assertEquals("About it", p.description)
    }

    @Test
    fun aPackOnTechnicsSolderListsItsBuildsRecommendedFirst() = runBlocking {
        routeBuild()
        info("the-1122-pack", solder = "https://solder.technicpack.net/api/")
        h.apis.route("solder.technicpack.net/api/modpack/the-1122-pack", """{"recommended":"1.6.5","latest":"1.6.6","builds":["1.6.4","1.6.5","1.6.6"]}""")
        val versions = repo.modpackVersions("the-1122-pack")
        assertEquals(listOf("1.6.5", "1.6.6", "1.6.4"), versions.map { it.versionId })
        assertEquals("https://solder.technicpack.net/api/modpack/the-1122-pack/1.6.5", versions.first().downloadUrl)
        assertEquals("The the-1122-pack Pack", versions.first().projectTitle)
    }

    @Test
    fun packsHostedWhereTheGuardDoesNotReachAreBrowserDownloads() = runBlocking {
        routeBuild()
        info("other-solder", solder = "https://solder.example.com/api/")
        info("dropbox", url = "https://www.dropbox.com/s/x/pack.zip")
        info("plain-http", url = "http://dl.example.net/pack.zip")
        info("github", url = "https://github.com/me/pack/releases/download/v2/pack.zip")
        for (slug in listOf("other-solder", "dropbox", "plain-http")) {
            val v = repo.modpackVersions(slug).single()
            assertNull(slug, v.downloadUrl)
            assertEquals("https://www.technicpack.net/modpack/$slug.1", v.websiteUrl)
        }
        val github = repo.modpackVersions("github").single()
        assertEquals("2.0", github.versionId)
        assertEquals(listOf("1.12.2"), github.gameVersions)
        assertEquals("https://github.com/me/pack/releases/download/v2/pack.zip", github.downloadUrl)
    }

    @Test
    fun aSolderBuildIsPutTogetherIntoOneTechnicZipWhereTheLastModWins() = runBlocking {
        routeBuild()
        info("the-1122-pack", solder = "https://solder.technicpack.net/api/")
        h.apis.route("solder.technicpack.net/api/modpack/the-1122-pack", """{"recommended":"1.6.6","builds":["1.6.6"]}""")
        val core = zipBytes("bin/modpack.jar" to "forge", "config/shared.cfg" to "core")
        val configs = zipBytes("config/shared.cfg" to "configs", "mods/a.jar" to "a")
        h.apis.route("mirror-mods.technicpack.net/mods/core/core-1.zip", core)
        h.apis.route("mirror-mods.technicpack.net/mods/configs/configs-1.zip", configs)
        h.apis.route(
            "solder.technicpack.net/api/modpack/the-1122-pack/1.6.6",
            """{"minecraft":"1.12.2","mods":[
                {"name":"core","version":"1","md5":"${md5(core)}","url":"https://mirror-mods.technicpack.net/mods/core/core-1.zip","filesize":${core.size}},
                {"name":"configs","version":"1","md5":"${md5(configs)}","url":"https://mirror-mods.technicpack.net/mods/configs/configs-1.zip","filesize":${configs.size}}
            ]}""",
        )
        val dir = File(tmp.root, "incoming/p").apply { mkdirs() }
        var lastDone = 0L
        val file = repo.packFile(repo.modpackVersions("the-1122-pack").single(), dir) { done, _ -> lastDone = done }
        assertEquals("the importer names the instance after the zip", "The the-1122-pack Pack.zip", file.name)
        assertEquals((core.size + configs.size).toLong(), lastDone)
        assertFalse(File(dir, "parts").exists())
        ZipFile(file).use { zip ->
            fun text(name: String) = zip.getInputStream(zip.getEntry(name)).readBytes().decodeToString()
            assertEquals("forge", text("bin/modpack.jar"))
            assertEquals("configs", text("config/shared.cfg"))
            assertEquals("a", text("mods/a.jar"))
        }
        assertEquals(md5(core), h.downloader.requests.first { it.url.endsWith("core-1.zip") }.md5)
    }

    @Test
    fun aZipPackIsDownloadedAsItIs() = runBlocking {
        routeBuild()
        info("github", url = "https://github.com/me/pack/releases/download/v2/pack.zip")
        val zip = zipBytes("bin/version.json" to "{}")
        h.apis.route("github.com/me/pack/releases/download/v2/pack.zip", zip)
        val file = repo.packFile(repo.modpackVersions("github").single(), File(tmp.root, "z").apply { mkdirs() }) { _, _ -> }
        assertEquals("The github Pack.zip", file.name)
        assertTrue(file.readBytes().contentEquals(zip))
    }
}
