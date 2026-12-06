package com.phonelauncher.content.mods

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.testing.FakeApis
import com.phonelauncher.content.testing.instance
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModrinthRepositoryTest {
    private val apis = FakeApis()
    private val repo = ModrinthRepository(ModrinthApi(ContentHttp(apis.client, Dispatchers.IO)))

    @After fun close() = apis.close()

    private fun query(seen: FakeApis.Seen, name: String) = "http://x${seen.path}?${seen.query}".toHttpUrl().queryParameter(name)

    @Test
    fun searchPrefillsFacetsAndMapsHits() = runTest {
        apis.routeFixture("api.modrinth.com/v2/search", "modrinth/search.json")
        val page = repo.search(ModSearchQuery(text = "sodium", minecraftVersion = "1.21.1", loader = Loader.QUILT, categories = listOf("optimization")))

        val seen = apis.seen("api.modrinth.com").first { it.path.endsWith("/search") }
        assertEquals("sodium", query(seen, "query"))
        assertEquals(
            """[["project_type:mod"],["versions:1.21.1"],["categories:quilt","categories:fabric"],["categories:optimization"]]""",
            query(seen, "facets"),
        )
        assertEquals("20", query(seen, "limit"))
        assertEquals(49, page.totalHits)
        assertEquals(listOf("Sodium", "Sodium Extra", "Reese's Sodium Options"), page.hits.map { it.title })
        val sodium = page.hits.first()
        assertEquals(ModSource.MODRINTH, sodium.source)
        assertEquals("AANobbMI", sodium.projectId)
        assertEquals("sodium", sodium.slug)
        assertTrue(Loader.FABRIC in sodium.loaders)
        assertTrue(sodium.categories.none { it == "fabric" || it == "quilt" || it == "neoforge" })
        assertTrue("1.21.1" in sodium.gameVersions)
    }

    @Test
    fun shaderSearchHasNoLoaderFacet() {
        val facets = ModrinthRepository.facets(ModSearchQuery("x", ProjectType.SHADER, "1.21.1", Loader.FABRIC))
        assertEquals(listOf(listOf("project_type:shader"), listOf("versions:1.21.1")), facets)
    }

    @Test
    fun projectMapsLoadersAndVersions() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/iris", "modrinth/project_iris.json")
        val p = repo.project("iris")
        assertEquals("YL57xq9U", p.projectId)
        assertEquals("Iris Shaders", p.title)
        assertTrue(p.loaders.containsAll(setOf(Loader.FABRIC, Loader.NEOFORGE)))
    }

    @Test
    fun versionsFilterByInstanceAndMapDependencies() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/iris/version", "modrinth/versions_iris.json")
            .routeFixture("api.modrinth.com/v2/project/iris", "modrinth/project_iris.json")
        val versions = repo.versions("iris", instance("i", "1.21.1", Loader.FABRIC))

        val seen = apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }
        assertEquals("""["1.21.1"]""", query(seen, "game_versions"))
        assertEquals("""["fabric","minecraft","iris","optifine","canvas","vanilla"]""", query(seen, "loaders"))

        assertEquals(4, versions.size)
        val newest = versions.first()
        assertEquals("bAo1Qhte", newest.versionId)
        assertEquals("1.8.14-beta.1+1.21.1-fabric", newest.version)
        assertEquals("iris-fabric-1.8.14-beta.1+mc1.21.1.jar", newest.fileName)
        assertEquals("6776c0340845887477bfa463acc736ce7fcb6de5", newest.sha1)
        assertEquals(128, newest.sha512!!.length)
        assertTrue(newest.downloadUrl!!.startsWith("https://cdn.modrinth.com/"))
        assertEquals(listOf(DependencyKind.REQUIRED), newest.dependencies.map { it.kind })
        assertEquals("AANobbMI", newest.dependencies.single().projectId)
        assertEquals(setOf(Loader.FABRIC, Loader.QUILT), versions[1].loaders)
        assertEquals(ProjectType.MOD, newest.projectType)
    }

    @Test
    fun projectTypeComesFromVersionLoaders() {
        assertEquals(ProjectType.SHADER, ModrinthRepository.projectTypeOf(listOf("iris", "optifine")))
        assertEquals(ProjectType.RESOURCEPACK, ModrinthRepository.projectTypeOf(listOf("minecraft")))
        assertEquals(ProjectType.MOD, ModrinthRepository.projectTypeOf(listOf("fabric", "quilt")))
        assertEquals(null, ModrinthRepository.projectTypeOf(listOf("datapack")))
    }

    @Test
    fun optionalDependenciesMap() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/sodium-extra/version", "modrinth/versions_sodium_extra.json")
            .route("api.modrinth.com/v2/project/sodium-extra", "{\"id\":\"PtjYWJkn\",\"title\":\"Sodium Extra\",\"project_type\":\"mod\"}")
        val kinds = repo.versions("sodium-extra", instance("s", "1.21.1", Loader.FABRIC)).flatMap { v -> v.dependencies.map { it.kind } }.toSet()
        assertEquals(setOf(DependencyKind.REQUIRED, DependencyKind.OPTIONAL), kinds)
        assertEquals(DependencyKind.INCOMPATIBLE, ModrinthRepository.dependencyKind("incompatible"))
        assertEquals(DependencyKind.EMBEDDED, ModrinthRepository.dependencyKind("embedded"))
    }

    @Test
    fun updatesPostHashesAndDropUpToDateFiles() = runTest {
        apis.routeFixture("api.modrinth.com/v2/version_files/update", "modrinth/update.json")
        val old1 = "292dd61803e8e7c0f18db77a11b1aaaaa6b07ccc"
        val old2 = "68d009b24b21970635ecf203d367477706601da1"
        val updates = repo.updates(listOf(old1, old2), instance("i", "1.21.1", Loader.FABRIC))

        val seen = apis.seen("api.modrinth.com").single()
        assertEquals("POST", seen.method)
        val body = Json.parseToJsonElement(seen.body).jsonObject
        assertEquals("sha1", body["algorithm"]!!.jsonPrimitive.content)
        assertEquals(listOf(old1, old2), body["hashes"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("fabric"), body["loaders"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("1.21.1"), body["game_versions"]!!.jsonArray.map { it.jsonPrimitive.content })

        assertEquals(setOf(old1, old2), updates.keys)
        assertEquals("bAo1Qhte", updates.getValue(old1).versionId)

        val current = "6776c0340845887477bfa463acc736ce7fcb6de5"
        apis.requests.clear()
        val none = repo.updates(listOf(current, old1), instance("i", "1.21.1", Loader.FABRIC))
        assertEquals(emptySet<String>(), none.keys)
    }

    @Test
    fun packUpdatesAskUnderThePacksLoadersAndKeepTheirType() = runTest {
        apis.routeFixture("api.modrinth.com/v2/version_files/update", "modrinth/update.json")
        val old1 = "292dd61803e8e7c0f18db77a11b1aaaaa6b07ccc"
        val inst = instance("i", "1.21.1", Loader.FABRIC)
        fun loaders() = Json.parseToJsonElement(apis.seen("api.modrinth.com").last().body).jsonObject["loaders"]!!.jsonArray.map { it.jsonPrimitive.content }

        val shaders = repo.updates(listOf(old1), inst, ProjectType.SHADER)
        assertEquals(listOf("iris", "optifine"), loaders())
        assertEquals(ProjectType.SHADER, shaders.getValue(old1).projectType)

        val packs = repo.updates(listOf(old1), inst, ProjectType.RESOURCEPACK)
        assertEquals(listOf("minecraft"), loaders())
        assertEquals(ProjectType.RESOURCEPACK, packs.getValue(old1).projectType)

        val dataPacks = repo.updates(listOf(old1), inst, ProjectType.DATAPACK)
        assertEquals(listOf("datapack"), loaders())
        assertEquals(ProjectType.DATAPACK, dataPacks.getValue(old1).projectType)

        apis.requests.clear()
        assertEquals(emptyMap<String, Any>(), repo.updates(listOf(old1), inst, ProjectType.MODPACK))
        assertEquals(0, apis.seen("api.modrinth.com").size)
    }

    @Test
    fun projectTypeComesFromTheProject() = runTest {
        apis.route("api.modrinth.com/v2/project/faithful", """{"id":"F1","title":"Faithful","project_type":"resourcepack"}""")
            .route(
                "api.modrinth.com/v2/project/faithful/version",
                """[{"id":"v1","project_id":"F1","version_number":"1","loaders":["fabric"],"game_versions":["1.21.1"],
                   "files":[{"url":"https://cdn.modrinth.com/data/F1/versions/v1/faithful.zip","filename":"faithful.zip","primary":true,
                   "hashes":{"sha1":"${"a".repeat(40)}"},"size":10}],"dependencies":[]}]""",
            )
        val v = repo.versions("faithful", instance("i", "1.21.1", Loader.FABRIC)).single()
        assertEquals(ProjectType.RESOURCEPACK, v.projectType)
        assertEquals(ProjectType.SHADER, ModrinthRepository.projectTypeNamed("shader"))
        assertEquals(ProjectType.MODPACK, ModrinthRepository.projectTypeNamed("modpack"))
    }

    @Test
    fun dataPacksAreNotJudgedOnGameVersions() {
        val file = ModrinthApi.VersionFile(url = "https://cdn.modrinth.com/data/x/dp.zip", filename = "dp.zip", hashes = mapOf("sha1" to "a".repeat(40)), primary = true, size = 1)
        val dataPack = ModrinthApi.Version(id = "v", projectId = "p", gameVersions = listOf("1.20.1"), loaders = listOf("datapack"), files = listOf(file))
        assertEquals(emptyList<String>(), ModrinthRepository.toMetadata(dataPack, null)!!.gameVersions)
        val hybrid = dataPack.copy(loaders = listOf("datapack", "fabric"))
        assertEquals(listOf("1.20.1"), ModrinthRepository.toMetadata(hybrid, null)!!.gameVersions)
    }

    @Test
    fun searchCarriesEachHitsDependencies() = runTest {
        apis.routeFixture("api.modrinth.com/v2/search", "modrinth/search_sodium_1214.json")
            .routeFixture("api.modrinth.com/v2/versions", "modrinth/versions_sodium_1214.json")
        val page = repo.search(ModSearchQuery(text = "sodium", minecraftVersion = "1.21.4", loader = Loader.FABRIC))

        val lookup = apis.seen("api.modrinth.com").single { it.path.endsWith("/versions") }
        assertEquals(20, Json.parseToJsonElement(query(lookup, "ids")!!).jsonArray.size)
        val byId = page.hits.associateBy { it.projectId }
        assertEquals(emptyList<Any>(), byId.getValue("AANobbMI").dependencies)
        val extra = byId.getValue("PtjYWJkn").dependencies
        assertEquals(listOf("AANobbMI"), extra.filter { it.kind == DependencyKind.REQUIRED }.map { it.projectId })
        assertEquals(setOf("YL57xq9U", "Bh37bMuy"), extra.filter { it.kind == DependencyKind.OPTIONAL }.mapNotNull { it.projectId }.toSet())
        assertEquals(DependencyKind.INCOMPATIBLE, byId.getValue("sTkQBVyo").dependencies.single { it.projectId == "Bh37bMuy" }.kind)
    }

    @Test
    fun searchStillWorksWhenTheDependencyLookupFails() = runTest {
        apis.routeFixture("api.modrinth.com/v2/search", "modrinth/search_sodium_1214.json")
        val page = repo.search(ModSearchQuery(text = "sodium", minecraftVersion = "1.21.4", loader = Loader.FABRIC))
        assertEquals(20, page.hits.size)
        assertTrue(page.hits.all { it.dependencies.isEmpty() })
    }

    @Test
    fun neoForge1201AlsoAsksForForgeBuilds() = runTest {
        apis.route("api.modrinth.com/v2/project/jei/version", "[]")
            .route("api.modrinth.com/v2/project/jei", "{\"id\":\"u6dRKJwZ\",\"title\":\"JEI\",\"project_type\":\"mod\"}")
            .route("api.modrinth.com/v2/version_files/update", "{}")
            .route("api.modrinth.com/v2/version_files", "{}")
        val neo1201 = instance("n", "1.20.1", Loader.NEOFORGE)
        repo.versions("jei", neo1201)
        repo.updates(listOf("a".repeat(40)), neo1201)

        val versionLoaders = query(apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }, "loaders")!!
        assertTrue(versionLoaders, "\"forge\"" in versionLoaders)
        val update = Json.parseToJsonElement(apis.seen("api.modrinth.com").single { it.path.endsWith("/update") }.body).jsonObject
        assertEquals(listOf("neoforge"), update["loaders"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue("categories:forge" in ModrinthRepository.facets(ModSearchQuery("x", ProjectType.MOD, "1.20.1", Loader.NEOFORGE)).flatten())

        apis.requests.clear()
        repo.versions("jei", instance("n", "1.21.1", Loader.NEOFORGE))
        val newer = query(apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }, "loaders")!!
        assertFalse(newer, "\"forge\"" in newer)
    }

    @Test
    fun aJarMovesOnlyToABuildOfItsOwnLoaderAndTheInstancesMinecraftVersion() = runTest {
        val jar = "b".repeat(40)
        apis.route("api.modrinth.com/v2/version_files/update", "{}")
            .route("api.modrinth.com/v2/version_files", "{\"$jar\":${mrVersion("old", "\"fabric\"", "2026-01-01T00:00:00Z", jar)}}")

        repo.updatesKeepingLoader(listOf(jar), instance("f", "1.20.1", Loader.FORGE))

        val update = Json.parseToJsonElement(apis.seen("api.modrinth.com").single { it.path.endsWith("/update") }.body).jsonObject
        assertEquals(listOf("fabric"), update["loaders"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("1.20.1"), update["game_versions"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun aJarNobodyKnowsHasNoLoaderToKeepAndGetsNoUpdate() = runTest {
        apis.route("api.modrinth.com/v2/version_files/update", "{}").route("api.modrinth.com/v2/version_files", "{}")

        assertEquals(emptyMap<String, Any>(), repo.updatesKeepingLoader(listOf("c".repeat(40)), instance("f", "1.20.1", Loader.FORGE)))
        assertTrue(apis.seen("api.modrinth.com").none { it.path.endsWith("/update") })
    }

    private fun mrVersion(id: String, loaders: String, date: String, sha1: String = id.padEnd(40, '0')) =
        """{"id":"$id","project_id":"jei","version_number":"$id","loaders":[$loaders],"game_versions":["1.20.1"],"date_published":"$date",
            "files":[{"url":"https://cdn.modrinth.com/data/jei/versions/$id/$id.jar","filename":"$id.jar","primary":true,"hashes":{"sha1":"$sha1"},"size":1}]}"""

    @Test
    fun neoForge1201OffersForgeBuildsOnlyWhenTheProjectHasNoNeoForgeBuild() = runTest {
        apis.route("api.modrinth.com/v2/project/jei", "{\"id\":\"jei\",\"title\":\"JEI\",\"project_type\":\"mod\"}")
            .route("api.modrinth.com/v2/project/jei/version", "[${mrVersion("neo", "\"neoforge\"", "2024-01-01")},${mrVersion("forge", "\"forge\"", "2024-06-01")}]")
        val neo1201 = instance("n", "1.20.1", Loader.NEOFORGE)
        assertEquals(listOf("neo"), repo.versions("jei", neo1201).map { it.versionId })

        apis.route("api.modrinth.com/v2/project/jei/version", "[${mrVersion("forge", "\"forge\"", "2024-06-01")}]")
        assertEquals(listOf("forge"), repo.versions("jei", neo1201).map { it.versionId })
    }

    @Test
    fun neoForge1201NeverUpdatesANeoForgeJarToAForgeOne() = runTest {
        val mine = "c".repeat(40)
        apis.route("api.modrinth.com/v2/version_files/update", "{\"$mine\":${mrVersion("forge", "\"forge\"", "2024-06-01")}}")
            .route("api.modrinth.com/v2/version_files", "{\"$mine\":${mrVersion("old", "\"neoforge\"", "2024-01-01", mine)}}")
        val neo1201 = instance("n", "1.20.1", Loader.NEOFORGE)
        assertTrue(repo.updates(listOf(mine), neo1201).isEmpty())

        apis.route("api.modrinth.com/v2/version_files", "{\"$mine\":${mrVersion("old", "\"forge\"", "2024-01-01", mine)}}")
        assertEquals("a Forge jar may still get a Forge update", "forge", repo.updates(listOf(mine), neo1201).getValue(mine).versionId)
    }

    @Test
    fun neoForge1201AlsoTakesForgeBuildsWhenPickingAndSearching() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/iris/version", "modrinth/versions_iris.json")
            .routeFixture("api.modrinth.com/v2/project/iris", "modrinth/project_iris.json")
            .routeFixture("api.modrinth.com/v2/search", "modrinth/search.json")
        repo.versions("iris", instance("n", "1.20.1", Loader.NEOFORGE))
        repo.search(ModSearchQuery("", minecraftVersion = "1.20.1", loader = Loader.NEOFORGE))

        val listed = apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }
        assertTrue(query(listed, "loaders")!!.startsWith("""["neoforge","forge""""))
        val search = apis.seen("api.modrinth.com").single { it.path.endsWith("/search") }
        assertTrue(query(search, "facets")!!.contains("""["categories:neoforge","categories:forge"]"""))
    }

    @Test
    fun neoForgeOnANewerVersionDoesNotTakeForgeBuilds() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/iris/version", "modrinth/versions_iris.json")
            .routeFixture("api.modrinth.com/v2/project/iris", "modrinth/project_iris.json")
        repo.versions("iris", instance("n", "1.21.1", Loader.NEOFORGE))
        val listed = apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }
        assertTrue(!query(listed, "loaders")!!.contains(""""forge""""))
    }

    @Test
    fun aVanillaInstanceIsNotOfferedModBuilds() = runTest {
        apis.routeFixture("api.modrinth.com/v2/project/iris/version", "modrinth/versions_iris.json")
            .routeFixture("api.modrinth.com/v2/project/iris", "modrinth/project_iris.json")
        repo.versions("iris", instance("v", "1.21.1", Loader.VANILLA))
        val listed = apis.seen("api.modrinth.com").single { it.path.endsWith("/version") }
        val loaders = query(listed, "loaders")
        assertEquals("""["minecraft","iris","optifine","canvas","vanilla"]""", loaders)
    }

    @Test
    fun categoriesAreCachedAcrossProjectTypesAndAvailableSynchronously() = runTest {
        apis.route(
            "api.modrinth.com/v2/tag/category",
            """[
                {"name":"realistic","project_type":"shader","header":"categories"},
                {"name":"optimization","project_type":"mod","header":"categories"},
                {"name":"vanilla-like","project_type":"shader","header":"categories"},
                {"name":"ignored-header","project_type":"shader","header":"features"}
            ]""",
        )
        assertEquals(emptyList<Any>(), repo.cachedCategories(ProjectType.SHADER))

        val shaders = repo.categories(ProjectType.SHADER)
        assertEquals(listOf("realistic", "vanilla-like"), shaders.map { it.id })
        assertEquals(shaders, repo.cachedCategories(ProjectType.SHADER))

        val mods = repo.categories(ProjectType.MOD)
        assertEquals(listOf("optimization"), mods.map { it.id })
        assertEquals(mods, repo.cachedCategories(ProjectType.DATAPACK))
        assertEquals(mods, repo.cachedCategories(ProjectType.MOD))
        assertEquals(1, apis.seen("api.modrinth.com").count { it.path.endsWith("/tag/category") })
    }
}
