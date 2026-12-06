package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Finds the project that ships a loader mod id. Search is filtered by the instance's loader and Minecraft version;
 * a candidate counts only when its downloaded jar declares (or provides) the id. Exact slug matches are tried first,
 * then the most downloaded. The fetched jar of the match is returned ready to install; rejected ones are deleted.
 */
internal class ModLookup(
    private val repo: ModRepository,
    private val mods: ModInstaller,
    private val io: CoroutineDispatcher,
) {
    class Match(val project: ModProject, val meta: ModMetadata, val cached: File)

    /** Null when no candidate declares [modId]. Throws when the search fails, or when every candidate failed to load. */
    suspend fun find(modId: String, instance: Instance): Match? {
        val id = modId.lowercase()
        require(DefaultFixApplier.SLUG.matches(id)) { "$modId is not a mod id" }
        if (instance.loader == Loader.VANILLA) return null
        // Modrinth search finds nothing for "cloth_config" but does for "cloth config".
        val hits = search(id, instance).ifEmpty {
            val words = id.replace('_', ' ').replace('-', ' ')
            if (words != id) search(words, instance) else emptyList()
        }
        val candidates = hits.filter { it.source == repo.source && DefaultFixApplier.SLUG.matches(it.projectId) }
            .sortedWith(compareByDescending<ModProject> { slugMatches(it.slug, id) }.thenByDescending { it.downloads })
            .take(MAX_CANDIDATES)
        var failure: Exception? = null
        for (c in candidates) {
            try {
                val meta = repo.newest(c.projectId, instance) ?: continue
                val cached = mods.fetch(meta)
                val ids = withContext(io) { runCatching { JarModIds.read(cached) }.getOrDefault(emptySet()) }
                if (id in ids) return Match(c, meta, cached)
                withContext(io) { cached.delete() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
        }
        failure?.let { throw it }
        return null
    }

    private suspend fun search(text: String, instance: Instance): List<ModProject> = repo.search(
        ModSearchQuery(text = text, type = ProjectType.MOD, minecraftVersion = instance.minecraftVersion, loader = instance.loader, limit = SEARCH_LIMIT),
    ).hits

    private fun slugMatches(slug: String, id: String) = slug.equals(id, ignoreCase = true) || slug.equals(id.replace('_', '-'), ignoreCase = true)

    companion object {
        const val SEARCH_LIMIT = 10
        const val MAX_CANDIDATES = 3
    }
}

/** The newest version of [projectId] for [instance]. */
internal suspend fun ModRepository.newest(projectId: String, instance: Instance): ModMetadata? = versions(projectId, instance).firstOrNull()
