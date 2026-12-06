package com.phonelauncher.content.mods

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.testing.FakeApis
import com.phonelauncher.content.testing.FakeDownloader
import com.phonelauncher.content.testing.FakePaths
import com.phonelauncher.content.testing.instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SearchSort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Searching and installing packs with Modrinth's recorded answers for Complementary Reimagined on 1.21.1.
 * The recorded file hashes were swapped for those of [zip], which stands in for the real download.
 */
class PackDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val apis = FakeApis()
    private val repo = ModrinthRepository(ModrinthApi(ContentHttp(apis.client, Dispatchers.IO)))
    private val paths by lazy { FakePaths(tmp.root) }
    private val installer by lazy { DefaultModInstaller(FakeDownloader(apis.client), paths, ModInfoStore(paths, Dispatchers.IO), Dispatchers.IO) }
    private val game = instance("g", "1.21.1", Loader.FABRIC)
    private val zip = "fake shader zip".toByteArray()

    @After fun close() = apis.close()

    private fun query(seen: FakeApis.Seen, name: String) = "http://x${seen.path}?${seen.query}".toHttpUrl().queryParameter(name)

    @Test
    fun shaderSearchUsesTheShaderFacetAndInstallsIntoShaderpacks() = runTest {
        apis.routeFixture("api.modrinth.com/v2/search", "modrinth/search_shader_complementary.json")
            .routeFixture("api.modrinth.com/v2/project/HVnmMxH1/version", "modrinth/versions_shader_complementary.json")
            .routeFixture("api.modrinth.com/v2/project/HVnmMxH1", "modrinth/project_shader_complementary.json")
            .route("cdn.modrinth.com/data/HVnmMxH1/versions/RKfUB9VC/ComplementaryReimagined_r5.10.zip", zip)

        val page = repo.search(ModSearchQuery("complementary", ProjectType.SHADER, "1.21.1", Loader.FABRIC, sort = SearchSort.DOWNLOADS))
        val search = apis.seen("api.modrinth.com").single { it.path.endsWith("/search") }
        assertEquals("""[["project_type:shader"],["versions:1.21.1"]]""", query(search, "facets"))
        assertEquals("downloads", query(search, "index"))
        assertEquals("Complementary Shaders - Reimagined", page.hits.first().title)

        val versions = repo.versions(page.hits.first().projectId, game, ProjectType.SHADER)
        val listed = apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }
        assertEquals("""["iris","optifine"]""", query(listed, "loaders"))
        assertEquals("""["1.21.1"]""", query(listed, "game_versions"))
        val newest = versions.first()
        assertEquals(ProjectType.SHADER, newest.projectType)
        assertEquals("ComplementaryReimagined_r5.10.zip", newest.fileName)

        installer.install(installer.fetch(newest), newest, game)
        val shaderpacks = File(paths.gameDir("g"), "shaderpacks")
        assertTrue(File(shaderpacks, "ComplementaryReimagined_r5.10.zip").isFile)
        assertFalse(File(paths.modsDir("g"), "ComplementaryReimagined_r5.10.zip").exists())
        assertEquals(listOf("HVnmMxH1"), installer.packs(game, ProjectType.SHADER).map { it.projectId })
        assertTrue(installer.packs(game, ProjectType.RESOURCEPACK).isEmpty())

        File(shaderpacks, "ComplementaryReimagined_r5.10.zip").renameTo(File(shaderpacks, "ComplementaryReimagined_r5.10.zip.disabled"))
        assertEquals(listOf("HVnmMxH1"), installer.packs(game, ProjectType.SHADER).map { it.projectId })

        File(shaderpacks, "ComplementaryReimagined_r5.10.zip.disabled").delete()
        assertTrue(installer.packs(game, ProjectType.SHADER).isEmpty())
    }

    @Test
    fun resourceAndDataPacksGoToTheirOwnFolders() {
        val meta = ModMetadata(source = ModSource.MODRINTH, projectId = "p", name = "p")
        assertEquals(File(paths.gameDir("g"), "resourcepacks"), installer.targetDir(meta.copy(projectType = ProjectType.RESOURCEPACK), game))
        assertEquals(File(paths.gameDir("g"), "datapacks"), installer.targetDir(meta.copy(projectType = ProjectType.DATAPACK), game))
        assertEquals(paths.modsDir("g"), installer.targetDir(meta.copy(projectType = ProjectType.MOD), game))
    }

    @Test
    fun packSearchesUseTheirProjectTypeFacet() {
        assertEquals(
            listOf(listOf("project_type:resourcepack"), listOf("versions:1.21.1")),
            ModrinthRepository.facets(ModSearchQuery("", ProjectType.RESOURCEPACK, "1.21.1", Loader.FABRIC)),
        )
        assertEquals(
            listOf(listOf("project_type:datapack"), listOf("versions:1.21.1"), listOf("categories:magic")),
            ModrinthRepository.facets(ModSearchQuery("", ProjectType.DATAPACK, "1.21.1", Loader.FABRIC, categories = listOf("magic"))),
        )
        assertEquals(
            listOf(listOf("project_type:modpack"), listOf("categories:fabric")),
            ModrinthRepository.facets(ModSearchQuery("", ProjectType.MODPACK, null, Loader.FABRIC)),
        )
    }
}
