package com.phonelauncher.app.domain

import com.phonelauncher.compat.index.RangeNeed
import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** A mod the pack's own mods required, installed as the newest Modrinth build their declared ranges accept. */
data class NewerBuild(val name: String, val version: String, val requiredBy: List<String>) {
    /** One work-output string, escaping delimiters so mod names containing '|' or ';' never corrupt decoding. */
    fun encode() = listOf(
        WontStart.escapeField(name),
        WontStart.escapeField(version),
        requiredBy.joinToString(";") { WontStart.escapeField(it) },
    ).joinToString("|")

    companion object {
        fun decode(s: String): NewerBuild? {
            val p = s.split('|')
            return if (p.size < 3) null else NewerBuild(
                WontStart.unescapeField(p[0]),
                WontStart.unescapeField(p[1]),
                p[2].split(';').filter { it.isNotEmpty() }.map(WontStart::unescapeField),
            )
        }
    }
}

object RangePick {
    /** The first of [versions] (newest first) whose version number every range in [ranges] accepts. A number that can't be read never counts. */
    fun newest(versions: List<ModMetadata>, ranges: List<RangeNeed>, minecraft: String? = null): ModMetadata? =
        versions.firstOrNull { v -> v.version?.let { n -> ranges.all { accepts(it, n, minecraft) } } == true }

    /** A Modrinth number often leads with the Minecraft version and trails with the loader ("1.12.2-6.0.10+forge"); the range is about the mod's own number. */
    private fun accepts(range: RangeNeed, number: String, minecraft: String?): Boolean {
        if (range.accepts(number) == true) return true
        val own = minecraft?.takeIf { number.startsWith("$it-") }?.let { number.removePrefix("$it-").substringBefore('+') } ?: return false
        return range.accepts(own) == true
    }
}

/**
 * Installs the mod a pack's mods require but the pack can't supply, when a dependent's own descriptor declares a version range
 * for it: the newest Modrinth version for the instance's Minecraft version and loader that every declared range accepts. With no
 * declared range nothing is installed.
 */
class NewerBuilds @Inject constructor(
    private val sources: ModSources,
    private val installer: ModInstaller,
    private val modIndex: ModIndex,
) {
    suspend fun install(instance: Instance, unmet: List<UnmetRequirement>, nameOf: (String) -> String): List<NewerBuild> {
        val added = ArrayList<NewerBuild>()
        for ((id, wanting) in unmet.groupBy { it.needs }) {
            val ranges = wanting.flatMap { it.ranges }.filter { it.declared }
            if (ranges.isEmpty()) continue
            var found: Found? = null
            try {
                found = find(sources.of(ModSource.MODRINTH), instance, id, ranges) ?: continue
                installer.install(found.file, found.meta, instance)
                val installed = found
                found = null
                added += NewerBuild(installed.meta.projectTitle ?: installed.meta.name, installed.meta.version.orEmpty(), wanting.map { nameOf(it.fileName) }.distinct())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                found?.let { f -> withContext(NonCancellable) { installer.discard(f.file) } }
            }
        }
        return added
    }

    private class Found(val meta: ModMetadata, val file: File)

    private suspend fun find(repo: com.phonelauncher.core.model.ModRepository, instance: Instance, modId: String, ranges: List<RangeNeed>): Found? {
        for (project in candidates(repo, instance, modId)) {
            val pick = RangePick.newest(repo.versions(project.projectId, instance), ranges, instance.minecraftVersion) ?: continue
            val file = installer.fetch(pick)
            var kept = false
            try {
                if (declares(file, modId)) {
                    kept = true
                    return Found(pick.copy(projectTitle = project.title, iconUrl = pick.iconUrl ?: project.iconUrl), file)
                }
            } finally {
                if (!kept) withContext(NonCancellable) { installer.discard(file) }
            }
        }
        return null
    }

    private suspend fun candidates(repo: com.phonelauncher.core.model.ModRepository, instance: Instance, modId: String): List<ModProject> {
        val slug = modId.lowercase().replace('_', '-')
        val exact = try {
            repo.project(slug)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val hits = runCatching {
            repo.search(ModSearchQuery(text = slug.replace('-', ' '), type = ProjectType.MOD, minecraftVersion = instance.minecraftVersion, loader = instance.loader, limit = SEARCH_LIMIT)).hits
        }.getOrElse { if (it is CancellationException) throw it else emptyList() }
        return (listOfNotNull(exact) + hits.sortedByDescending { it.downloads }).filter { it.source == repo.source }.distinctBy { it.projectId }.take(MAX_CANDIDATES)
    }

    private suspend fun declares(jar: File, modId: String): Boolean {
        val want = modId.lowercase().replace('_', '-')
        return modIndex.ownIdsOf(jar).any { it.lowercase().replace('_', '-') == want }
    }

    private companion object {
        const val SEARCH_LIMIT = 10
        const val MAX_CANDIDATES = 3
    }
}
