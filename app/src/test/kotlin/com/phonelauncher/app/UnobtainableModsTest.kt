package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.UnobtainableMods
import com.phonelauncher.content.http.HttpStatusException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.SinytraConnector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

internal fun modProject(id: String, slug: String = id, title: String = slug) =
    ModProject(ModSource.MODRINTH, id, slug, title, "", null, 0, null, emptyList(), setOf(Loader.FORGE), emptyList())

/** Modrinth as a table: [projects] by slug or id, the versions each has for the instance, and what a search finds. */
internal class StubModrinth(
    private val projects: Map<String, ModProject> = emptyMap(),
    private val builds: Map<String, Int> = emptyMap(),
    private val hits: List<ModProject> = emptyList(),
    private val projectFails: Boolean = false,
    private val searchFails: Boolean = false,
) : ModRepository {
    override val source = ModSource.MODRINTH
    override suspend fun search(query: ModSearchQuery): ModSearchPage {
        if (searchFails) throw IOException("offline")
        return ModSearchPage(hits, 0, hits.size)
    }
    override suspend fun project(projectId: String): ModProject {
        if (projectFails) throw IOException("offline")
        return projects[projectId] ?: throw HttpStatusException("https://api.modrinth.com/v2/project/$projectId", 404)
    }
    override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> =
        List(builds[projectId] ?: 0) { ModMetadata(ModSource.MODRINTH, projectId = projectId, name = "v$it") }
    override suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = emptyMap()
}

class UnobtainableModsTest {
    private val instance = Instance(id = "i", name = "Pack", minecraftVersion = "1.20.1", loader = Loader.FORGE, createdAtEpochMs = 0L)

    private suspend fun gone(repo: ModRepository, vararg ids: String) = UnobtainableMods(ModSources(listOf(repo))).of(instance, ids.toList())

    @Test
    fun aModModrinthDoesNotHaveIsUnobtainable() = runTest {
        assertEquals(setOf("twilightforest"), gone(StubModrinth(), "twilightforest"))
    }

    @Test
    fun aProjectWithABuildForThisGameIsObtainable() = runTest {
        val repo = StubModrinth(projects = mapOf("citadel" to modProject("P1", "citadel")), builds = mapOf("P1" to 2))
        assertEquals(emptySet<String>(), gone(repo, "citadel"))
    }

    @Test
    fun aProjectWithNoBuildForThisGameIsUnobtainable() = runTest {
        val repo = StubModrinth(projects = mapOf("citadel" to modProject("P1", "citadel")), builds = mapOf("P1" to 0))
        assertEquals(setOf("citadel"), gone(repo, "citadel"))
    }

    @Test
    fun aSearchHitWithTheSameNameIsObtainableWhenTheSlugIsNot() = runTest {
        val repo = StubModrinth(hits = listOf(modProject("P2", "twilight-forest", "Twilight Forest")))
        assertEquals(emptySet<String>(), gone(repo, "twilightforest"))
    }

    @Test
    fun aSearchHitWithAnotherNameDoesNotMakeItObtainable() = runTest {
        val repo = StubModrinth(hits = listOf(modProject("P3", "twilight-forest-cave-fix", "Twilight Forest Cave Fix")))
        assertEquals(setOf("twilightforest"), gone(repo, "twilightforest"))
    }

    @Test
    fun theFabricLayerIsNeverJudgedUnobtainable() = runTest {
        assertEquals(emptySet<String>(), gone(StubModrinth(), "fabric", "fabric-api", "fabric_resource_loader_v0"))
    }

    @Test
    fun aFailedLookupIsNeverAnAnswer() = runTest {
        assertEquals(emptySet<String>(), gone(StubModrinth(projectFails = true), "twilightforest"))
        assertEquals(emptySet<String>(), gone(StubModrinth(searchFails = true), "twilightforest"))
    }

    @Test
    fun aModTheLauncherKnowsIsLookedUpByItsProject() = runTest {
        val id = SinytraConnector.MODRINTH_ID
        val have = StubModrinth(projects = mapOf(id to modProject(id, "sinytra-connector")), builds = mapOf(id to 1))
        val none = StubModrinth(projects = mapOf(id to modProject(id, "sinytra-connector")))
        assertEquals(emptySet<String>(), gone(have, SinytraConnector.MOD_ID))
        assertEquals(setOf(SinytraConnector.MOD_ID), gone(none, SinytraConnector.MOD_ID))
    }
}
