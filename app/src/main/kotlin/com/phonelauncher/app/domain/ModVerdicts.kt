package com.phonelauncher.app.domain

import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.runsModsFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

fun ModProject.toMetadata() = ModMetadata(
    source = source,
    projectId = projectId,
    name = title,
    loaders = loaders,
    gameVersions = gameVersions,
    iconUrl = iconUrl,
    dependencies = dependencies,
)

/**
 * Quick verdicts that also count the required mods a game doesn't have yet: a mod is no better than a
 * required mod it would bring along. Looked-up dependencies are kept for the life of this object.
 */
class ModVerdicts(private val compat: CompatChecker) {
    private class Cached(val entry: Pair<String, CompatVerdict>?)

    /** Null entry for a required mod that can't load on this loader: a multi-loader version lists every loader's libraries. */
    private val looked = ConcurrentHashMap<Pair<ModSource, String>, Cached>()

    fun clear() {
        looked.clear()
    }

    /**
     * One verdict per entry of [mods], each a (title, metadata) pair from [repo]. With [fetchMissing] off, a required
     * mod that isn't in [mods] is left out rather than looked up, so nothing here touches the network.
     */
    suspend fun of(
        repo: ModRepository,
        mods: List<Pair<String, ModMetadata>>,
        ctx: CompatContext,
        fetchMissing: Boolean = true,
    ): List<CompatVerdict> {
        val installed = ctx.installedMods.filter { it.enabled }.mapNotNull { m -> m.metadata?.takeIf { it.source == repo.source }?.projectId }.toSet()
        val own = coroutineScope {
            mods.map { (_, meta) ->
                async { compat.quick(meta.copy(dependencies = meta.dependencies.filter { it.kind == DependencyKind.INCOMPATIBLE }), ctx) }
            }.awaitAll()
        }
        val known = mods.zip(own).mapNotNull { (m, v) -> m.second.projectId?.let { it to (m.first to v) } }.toMap()
        val needs = mods.map { (_, meta) ->
            meta.dependencies
                .filter { it.kind == DependencyKind.REQUIRED && it.projectId != meta.projectId }
                .mapNotNull { it.projectId }
                .filter { it !in installed }
                .distinct()
        }
        val all = if (fetchMissing) known + lookUp(repo, needs.flatten().filter { it !in known }.distinct(), ctx) else known
        return own.zip(needs) { v, ids -> withDependencies(v, ids.mapNotNull { all[it] }) }
    }

    /** Verdicts for required mods that are not in the list; ones that can't be looked up or are for another loader are left out. */
    private suspend fun lookUp(repo: ModRepository, ids: List<String>, ctx: CompatContext): Map<String, Pair<String, CompatVerdict>> {
        val missing = ids.filter { !looked.containsKey(repo.source to it) }
        val found = coroutineScope {
            missing.map { id ->
                async {
                    try {
                        val project = repo.project(id)
                        val forThisLoader = project.loaders.isEmpty() ||
                            ctx.instance.loader.runsModsFor(project.loaders, ctx.instance.minecraftVersion)
                        id to project.takeIf { forThisLoader }?.let {
                            it.title to compat.quick(it.toMetadata().copy(dependencies = emptyList()), ctx)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        found.forEach { (id, v) -> looked[repo.source to id] = Cached(v) }
        return ids.mapNotNull { id -> looked[repo.source to id]?.entry?.let { id to it } }.toMap()
    }
}

/** Each required mod worse than [own] adds its verdict as a reason, and the worst one sets the level. */
internal fun withDependencies(own: CompatVerdict, deps: List<Pair<String, CompatVerdict>>): CompatVerdict {
    val worse = deps.filter { (_, v) -> v.level.severity > own.level.severity }
    val worst = worse.maxByOrNull { it.second.level.severity }?.second ?: return own
    val reasons = worse.map { (name, v) ->
        CompatReason("dependency_${v.level.name.lowercase()}", v.level, ReasonSource.METADATA, DEPENDENCY_TEXT.getValue(v.level), mapOf("mod" to name))
    }
    return CompatVerdict(worst.level, own.reasons + reasons, (own.fixes + worse.flatMap { it.second.fixes }).distinct())
}

private val Level.severity: Int
    get() = when (this) {
        Level.WORKS -> 0
        Level.UNKNOWN -> 1
        Level.RISKY -> 2
        Level.BROKEN -> 3
    }

private val DEPENDENCY_TEXT = mapOf(
    Level.UNKNOWN to "Needs {mod}, which has not been checked here.",
    Level.RISKY to "Needs {mod}, which may not work here.",
    Level.BROKEN to "Needs {mod}, which does not work here.",
)
