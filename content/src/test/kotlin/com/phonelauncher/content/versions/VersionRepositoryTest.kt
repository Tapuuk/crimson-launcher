package com.phonelauncher.content.versions

import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.VersionType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VersionRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.root) }

    @After fun close() = h.close()

    @Test
    fun manifestMapsTypesAndHidesSnapshots() = runTest {
        h.routeMojang()
        val releases = h.versions.minecraftVersions(includeSnapshots = false)
        assertTrue(releases.none { it.type == VersionType.SNAPSHOT })
        val v = releases.single { it.id == "1.21.1" }
        assertEquals(VersionType.RELEASE, v.type)
        assertEquals(1723119885000L, v.releaseTimeEpochMs)
        assertTrue(releases.any { it.type == VersionType.OLD_BETA })
        assertTrue(h.versions.minecraftVersions(includeSnapshots = true).any { it.id == "26.4-snapshot-10" })
        assertEquals(1, h.apis.requests.size)
    }

    @Test
    fun experimentsListOnlyWhenAskedAndSortByReleaseTime() = runTest {
        h.routeMojang()
        assertTrue(h.versions.minecraftVersions(includeSnapshots = true).none { it.type == VersionType.EXPERIMENT })
        val all = h.versions.minecraftVersions(includeExperiments = true)
        val experiments = all.filter { it.type == VersionType.EXPERIMENT }
        assertEquals(MojangExperiments.versions.size, experiments.size)
        assertTrue(experiments.any { it.id == "1.18_experimental-snapshot-7" })
        assertEquals(all.sortedByDescending { it.releaseTimeEpochMs }, all)
        assertEquals(MojangExperiments.TYPE, h.versions.entry("1.14_combat-212796").type)
        assertTrue(MojangExperiments.versions.all { it.url.startsWith("https://piston-data.mojang.com/") && it.url.endsWith(".zip") })
    }

    @Test
    fun manifestFallsBackToDiskCopyWhenOffline() = runTest {
        h.routeMojang()
        h.versions.minecraftVersions()
        val offline = MojangVersionRepository(h.http, h.paths, h.io)
        h.apis.close()
        assertTrue(offline.minecraftVersions().any { it.id == "1.21.1" })
    }

    @Test
    fun loginPageInsteadOfManifestFallsBackToDiskCopy() = runTest {
        h.routeMojang()
        h.versions.minecraftVersions()
        val portal = MojangVersionRepository(h.http, h.paths, h.io)
        h.apis.route(manifestPath, "<html><body>Sign in to the hotel wifi</body></html>")
        assertTrue(portal.minecraftVersions().any { it.id == "1.21.1" })
    }

    @Test
    fun fabricAndQuiltVersionsNewestFirst() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.quiltmc.org/v3/versions/loader/1.21.1", "quilt/loaders_1.21.1.json")
        assertEquals(listOf("0.20.1", "0.20.0", "0.19.5"), h.versions.loaderVersions(Loader.FABRIC, "1.21.1"))
        val quilt = h.versions.loaderVersions(Loader.QUILT, "1.21.1")
        assertEquals(listOf("0.29.3-beta.1", "0.29.2", "0.29.1", "0.20.0-beta.9"), quilt)
        assertEquals("0.29.2", LoaderVersionOrder.preferred(quilt))
        assertEquals(emptyList<String>(), h.versions.loaderVersions(Loader.VANILLA, "1.21.1"))
        assertEquals(emptyList<String>(), h.versions.loaderVersions(Loader.FABRIC, "0.0"))
    }

    @Test
    fun forgeAndNeoForgeVersionsFromMavenMetadata() = runTest {
        h.apis.routeFixture("maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml", "forge/maven-metadata.xml")
            .routeFixture("maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml", "neoforge/maven-metadata.xml")
        assertEquals(listOf("52.1.2", "52.1.1", "52.1.0"), h.versions.loaderVersions(Loader.FORGE, "1.21.1"))
        assertEquals(listOf("21.1.267", "21.1.266", "21.1.265"), h.versions.loaderVersions(Loader.NEOFORGE, "1.21.1"))
        assertEquals(listOf("21.0.167"), h.versions.loaderVersions(Loader.NEOFORGE, "1.21"))
        assertEquals(listOf("26.3.0.113", "26.3.0.112"), h.versions.loaderVersions(Loader.NEOFORGE, "26.3"))
        assertEquals(listOf("26.1.2.127"), h.versions.loaderVersions(Loader.NEOFORGE, "26.1.2"))
    }

    @Test
    fun loaderListsAreCachedPerLoaderAndGameVersion() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
        var clock = 1_000_000L
        h.versions.now = { clock }
        val first = h.versions.loaderVersions(Loader.FABRIC, "1.21.1")
        assertEquals(first, h.versions.loaderVersions(Loader.FABRIC, "1.21.1"))
        assertEquals(1, h.apis.requests.size)
        clock += MojangVersionRepository.MAX_AGE_MS
        h.versions.loaderVersions(Loader.FABRIC, "1.21.1")
        assertEquals(2, h.apis.requests.size)
    }

    @Test
    fun cachedLoaderListIsOfferedFromDiskBeforeTheNetworkAnswers() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
        val fresh = h.versions.loaderVersions(Loader.FABRIC, "1.21.1")
        val reopened = MojangVersionRepository(h.http, h.paths, h.io)
        assertEquals(fresh, reopened.cachedLoaderVersions(Loader.FABRIC, "1.21.1"))
        assertNull(reopened.cachedLoaderVersions(Loader.QUILT, "1.21.1"))
        h.apis.close()
        assertEquals(fresh, reopened.loaderVersions(Loader.FABRIC, "1.21.1"))
    }

    @Test
    fun installerUrls() {
        assertEquals(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/1.21.1-52.1.2/forge-1.21.1-52.1.2-installer.jar",
            ForgeArtifacts.installerUrl(Loader.FORGE, "1.21.1", "52.1.2"),
        )
        assertEquals(
            ForgeArtifacts.installerUrl(Loader.FORGE, "1.21.1", "52.1.2"),
            ForgeArtifacts.installerUrl(Loader.FORGE, "1.21.1", "1.21.1-52.1.2"),
        )
        assertEquals(
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.267/neoforge-21.1.267-installer.jar",
            ForgeArtifacts.installerUrl(Loader.NEOFORGE, "1.21.1", "21.1.267"),
        )
        assertEquals(
            "https://maven.neoforged.net/releases/net/neoforged/forge/1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
            ForgeArtifacts.installerUrl(Loader.NEOFORGE, "1.20.1", "47.1.106"),
        )
        assertNull(ForgeArtifacts.versionPrefix(Loader.NEOFORGE, "26.4-snapshot-10"))
    }

    @Test
    fun preReleasesSortBelowReleases() {
        assertTrue(LoaderVersionOrder.compare("26.3.0.73", "26.3.0.73-beta") > 0)
        assertTrue(LoaderVersionOrder.compare("0.29.2", "0.29.10") < 0)
        assertTrue(LoaderVersionOrder.compare("1.2", "1.2.1") < 0)
    }

    @Test
    fun aMavenHiccupNeverReplacesAKnownLoaderList() = runTest {
        val maven = "maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml"
        h.apis.routeFixture(maven, "forge/maven-metadata.xml")
        var clock = 1_000_000L
        h.versions.now = { clock }
        val good = h.versions.loaderVersions(Loader.FORGE, "1.21.1")
        assertEquals(listOf("52.1.2", "52.1.1", "52.1.0"), good)

        clock += MojangVersionRepository.MAX_AGE_MS
        h.apis.unroute(maven)
        assertEquals(good, h.versions.loaderVersions(Loader.FORGE, "1.21.1"))

        clock += MojangVersionRepository.MAX_AGE_MS
        h.apis.route(maven, "<html>Service Unavailable</html>")
        assertEquals(good, h.versions.loaderVersions(Loader.FORGE, "1.21.1"))

        val reopened = MojangVersionRepository(h.http, h.paths, h.io)
        assertEquals(good, reopened.cachedLoaderVersions(Loader.FORGE, "1.21.1"))
    }

    private val manifestPath = "piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private fun manifestRequests() = h.apis.requests.count { it.path.endsWith("version_manifest_v2.json") }

    @Test
    fun manifestIsRefetchedAfterTenMinutes() = runTest {
        h.routeMojang()
        var clock = 1_000_000L
        h.versions.now = { clock }
        h.versions.manifest()
        clock += MojangVersionRepository.MAX_AGE_MS - 1
        h.versions.manifest()
        assertEquals(1, manifestRequests())
        clock += 1
        h.versions.manifest()
        assertEquals(2, manifestRequests())
        assertTrue(File(h.paths.cacheDir, "meta").list()!!.toList() == listOf("version_manifest_v2.json"))
    }

    @Test
    fun staleCopyIsUsedOnlyWhileTheNetworkFails() = runTest {
        h.routeMojang()
        h.versions.minecraftVersions()
        val offline = MojangVersionRepository(h.http, h.paths, h.io)
        h.apis.unroute(manifestPath)
        assertTrue(offline.minecraftVersions().any { it.id == "1.21.1" })
        assertTrue(offline.minecraftVersions().any { it.id == "1.21.1" })
        assertEquals(3, manifestRequests())

        h.apis.route(manifestPath, """{"versions":[{"id":"9.9","type":"release","url":"https://x/9.9.json","releaseTime":"2030-01-01T00:00:00+00:00","sha1":"${"a".repeat(40)}"}]}""")
        assertEquals(listOf("9.9"), offline.minecraftVersions().map { it.id })
        assertEquals(4, manifestRequests())
    }
}
