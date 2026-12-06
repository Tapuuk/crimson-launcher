package com.phonelauncher.app.domain

import com.phonelauncher.content.http.HttpStatusException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SinytraConnector
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Whether a mod id the pack needs can't be had from Modrinth for this instance. Only a definite answer counts: a failed request,
 * a rate limit or a search that errored leaves the mod "maybe obtainable", so nothing is turned off on a bad connection.
 */
class UnobtainableMods @Inject constructor(private val sources: ModSources) {
    suspend fun of(instance: Instance, ids: Collection<String>): Set<String> {
        val repo = sources.of(ModSource.MODRINTH)
        return ids.distinct().filter { unobtainable(repo, instance, it) }.toSet()
    }

    private suspend fun unobtainable(repo: ModRepository, instance: Instance, id: String): Boolean {
        if (squash(id).startsWith("fabric")) return false
        val slug = id.lowercase().replace('_', '-')
        val known = SinytraConnector.PROJECTS_BY_MOD_ID[id.lowercase()]
        val exact = try {
            repo.project(known ?: slug)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpStatusException) {
            if (e.code == NOT_FOUND) null else return false
        } catch (_: Exception) {
            return false
        }
        if (exact != null && hasBuild(repo, instance, exact) ?: return false) return false
        if (known != null) return true
        val hits = try {
            repo.search(ModSearchQuery(text = slug.replace('-', ' '), type = ProjectType.MOD, minecraftVersion = instance.minecraftVersion, loader = instance.loader, limit = SEARCH_LIMIT)).hits
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        val want = squash(id)
        return hits.none { h -> h.source == repo.source && (squash(h.slug) == want || squash(h.title) == want) }
    }

    /** True or false when Modrinth answered, null when it didn't. */
    private suspend fun hasBuild(repo: ModRepository, instance: Instance, project: ModProject): Boolean? = try {
        repo.versions(project.projectId, instance).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun squash(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    private companion object {
        const val NOT_FOUND = 404
        const val SEARCH_LIMIT = 10
    }
}
