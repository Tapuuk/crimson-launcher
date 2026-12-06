package com.phonelauncher.content.modpack

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SinytraConnector
import kotlinx.coroutines.CancellationException

/**
 * Mods a pack's files require and no pack file provides. The need comes from a file's verdict: the store names the
 * dependency by project, or the jar names a mod id the launcher maps to a project.
 */
internal class MissingFromPack(private val api: ModrinthApi, private val allowedUrl: (String) -> Boolean) {
    class Need(val projectId: String, val neededBy: List<String>)

    fun needs(entries: List<ModpackEntry>, tried: Set<String>): List<Need> {
        val have = entries.mapNotNull { it.meta.projectId }.toSet()
        val haveModIds = entries.mapNotNull { it.meta.modId?.lowercase() }.toSet()
        val byProject = LinkedHashMap<String, LinkedHashSet<String>>()
        for (e in entries) {
            val missing = e.verdict.reasons.filter { it.code == MISSING_DEPENDENCY || it.code == MAYBE_MISSING }
            val installs = e.verdict.fixes.filterIsInstance<Fix.InstallMod>().filter { it.source == ModSource.MODRINTH }
            for (r in missing) {
                val byFix = installs.singleOrNull { it.name == r.args["mod"] } ?: installs.singleOrNull()?.takeIf { missing.size == 1 }
                // A maybe-missing mod may be bundled in another jar, so only a mod the launcher knows is never bundled is added for it.
                val ids = listOfNotNull(byFix?.projectId?.takeIf { r.code == MISSING_DEPENDENCY }, known(r))
                for (id in ids) {
                    if (id in have || id in tried) continue
                    // A file the launcher could not identify may be the mod itself under another name.
                    if (r.code == MAYBE_MISSING && mayBeIt(entries, listOfNotNull(byFix?.name, r.args["mod"], r.args[CompatReason.MISSING_MOD_ID]))) continue
                    byProject.getOrPut(id) { LinkedHashSet() } += e.meta.name
                }
            }
            if (missing.isEmpty()) {
                for (dep in e.meta.dependencies) {
                    if (dep.kind != DependencyKind.REQUIRED || dep.gone) continue
                    val modId = dep.modId?.lowercase()
                    if (modId != null && modId in haveModIds) continue
                    val id = dep.projectId ?: modId?.let { SinytraConnector.PROJECTS_BY_MOD_ID[it] } ?: continue
                    if (id in have || id in tried) continue
                    if (mayBeIt(entries, listOfNotNull(dep.name, dep.modId))) continue
                    byProject.getOrPut(id) { LinkedHashSet() } += e.meta.name
                }
            }
        }
        return byProject.map { (id, names) -> Need(id, names.toList()) }
    }

    /** The newest version built for this game and a loader whose mods it runs, as a plan entry; null when Modrinth has none the launcher can download. */
    suspend fun resolve(need: Need, minecraft: String, loader: Loader, taken: Set<String>): ModpackEntry? {
        val loaders = ModrinthRepository.loaderNames(loader, minecraft) ?: listOf(loader.name.lowercase())
        val versions = quietly { api.projectVersions(need.projectId, listOf(minecraft), loaders) } ?: return null
        val version = versions.filter { it.versionType == "release" }.ifEmpty { versions }.maxByOrNull { it.datePublished.orEmpty() } ?: return null
        val file = version.files.firstOrNull { it.primary } ?: version.files.firstOrNull() ?: return null
        val sha1 = file.hashes["sha1"]?.lowercase()
        val sha512 = file.hashes["sha512"]?.lowercase()
        if (!allowedUrl(file.url) || (sha1 == null && sha512 == null)) return null
        val path = runCatching { SafePaths.relative("mods/${file.filename}", "mod file name") }.getOrNull()?.takeIf { it !in taken } ?: return null
        val project = quietly { api.project(need.projectId) }
        val meta = ModMetadata(
            source = ModSource.MODRINTH,
            projectId = need.projectId,
            versionId = version.id,
            name = project?.title ?: version.name ?: file.filename,
            projectTitle = project?.title,
            version = version.versionNumber,
            loaders = version.loaders.mapNotNull(ModrinthRepository::loaderOf).toSet(),
            gameVersions = version.gameVersions,
            dependencies = version.dependencies.mapNotNull { dep ->
                ModrinthRepository.dependencyKind(dep.dependencyType)?.takeIf { it == DependencyKind.REQUIRED && dep.projectId != null }
                    ?.let { ModDependency(kind = it, projectId = dep.projectId, name = dep.fileName) }
            },
            fileName = file.filename,
            downloadUrl = file.url,
            sha1 = sha1,
            sha512 = sha512,
            sizeBytes = file.size,
            iconUrl = project?.iconUrl,
            projectType = ProjectType.MOD,
        )
        return ModpackEntry(meta = meta, path = path, addedFor = need.neededBy)
    }

    private fun mayBeIt(entries: List<ModpackEntry>, names: List<String>): Boolean {
        val wanted = names.map(::norm).filter { it.length >= MIN_NAME }
        return entries.any { e -> e.meta.projectId == null && norm(e.path.substringAfterLast('/')).let { f -> wanted.any { it in f } } }
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun known(r: CompatReason): String? =
        listOfNotNull(r.args[CompatReason.MISSING_MOD_ID], r.args["mod"]).firstNotNullOfOrNull { SinytraConnector.PROJECTS_BY_MOD_ID[it.lowercase()] }
            ?: r.args["mod"]?.takeIf { it.equals(SinytraConnector.NAME, ignoreCase = true) }?.let { SinytraConnector.MODRINTH_ID }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val MISSING_DEPENDENCY = "missing_dependency"
        const val MAYBE_MISSING = "dependency_maybe_missing"
        const val MIN_NAME = 5
    }
}
