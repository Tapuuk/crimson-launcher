package com.phonelauncher.app.domain

import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.runsModsFor
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * A mod that installing another one brings along: either a version to install ([meta]) or an installed but
 * turned-off file to turn on ([turnOn]).
 */
data class RequiredMod(val title: String, val meta: ModMetadata?, val turnOn: String? = null, val slug: String? = null)

/**
 * [items] with each one after the required mods it lists that are also in [items], so every mod is scanned with its
 * dependencies already in place. Mods only being turned on come first. In a cycle the mod listed first goes after
 * the others, so A and B requiring each other come out as B, A.
 */
fun dependenciesFirst(items: List<RequiredMod>): List<RequiredMod> {
    val byProject = items.mapNotNull { r -> r.meta?.projectId?.let { it to r } }.toMap()
    val out = LinkedHashSet<RequiredMod>()
    val visiting = mutableSetOf<RequiredMod>()
    fun visit(r: RequiredMod) {
        if (r in out || !visiting.add(r)) return
        r.meta?.dependencies.orEmpty()
            .filter { it.kind == DependencyKind.REQUIRED }
            .mapNotNull { d -> d.projectId?.let(byProject::get) }
            .forEach(::visit)
        out += r
    }
    items.filter { it.meta == null }.forEach { out += it }
    items.forEach(::visit)
    return out.toList()
}

/**
 * The required mods a version brings along, and theirs in turn, newest version that fits the game first.
 * A mod counts as present when its project is installed or when an installed jar declares or provides its id,
 * so files added by hand are seen too. Mods for another loader and ones with no fitting version are left out.
 */
class RequiredMods(private val repo: ModRepository, private val modIndex: ModIndex) {
    /** Throws when a required mod's project or versions can't be fetched, so a missing one is never skipped silently. */
    suspend fun resolve(meta: ModMetadata, ctx: CompatContext): List<RequiredMod> {
        val instance = ctx.instance
        val present = present(ctx)
        val seen = mutableSetOf<String>().apply { meta.projectId?.let(::add) }
        val queue = ArrayDeque(required(meta))
        val out = mutableListOf<RequiredMod>()
        while (queue.isNotEmpty() && out.size < MAX) {
            val id = queue.removeFirst()
            if (!seen.add(id)) continue
            val byProject = present.best { it.mod.metadata?.projectId == id }
            if (byProject?.mod?.enabled == true) continue
            val project = repo.project(id)
            if (!project.fits(ctx)) continue
            val have = byProject ?: present.best { norm(project.slug) in it.ids }
            if (have != null) {
                if (!have.mod.enabled) out += RequiredMod(project.title, null, turnOn = have.mod.fileName, slug = project.slug)
                continue
            }
            val version = repo.versions(id, instance).firstOrNull() ?: continue
            out += RequiredMod(project.title, version.copy(projectTitle = project.title, iconUrl = version.iconUrl ?: project.iconUrl), slug = project.slug)
            queue += required(version)
        }
        return out
    }

    /**
     * The newest fitting version of the Modrinth project whose slug is [modId], for a jar that requires a mod its store
     * page doesn't list. Whether that project really is the mod is only known from its jar: see [declares].
     */
    suspend fun byModId(modId: String, ctx: CompatContext): RequiredMod? {
        val project = try {
            repo.project(norm(modId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!project.fits(ctx)) return null
        val version = repo.versions(project.projectId, ctx.instance).firstOrNull() ?: return null
        return RequiredMod(project.title, version.copy(projectTitle = project.title, iconUrl = version.iconUrl ?: project.iconUrl), slug = project.slug)
    }

    suspend fun declares(jar: File, modId: String): Boolean = modIndex.ownIdsOf(jar).any { norm(it) == norm(modId) }

    /**
     * What shader packs need on this instance: null when Iris, Oculus or OptiFine is already on, otherwise Iris or
     * Oculus (whichever runs here, with what it requires), or nothing when neither does. [repo] has to be Modrinth.
     */
    suspend fun shaderLoader(ctx: CompatContext): List<RequiredMod>? {
        val present = present(ctx)
        val on = present.any { p -> p.mod.enabled && (p.mod.metadata?.projectId in SHADER_LOADERS || p.ids.any { it in SHADER_MOD_IDS }) }
        if (on) return null
        for (id in SHADER_LOADERS) {
            val needs = ModMetadata(ModSource.MODRINTH, name = "", dependencies = listOf(ModDependency(DependencyKind.REQUIRED, projectId = id)))
            val offer = resolve(needs, ctx)
            if (offer.isNotEmpty()) return offer
        }
        return emptyList()
    }

    /**
     * The installed mod whose jar already declares or provides one of the ids [jar] declares or provides itself,
     * turned-on ones first. Ids of jars nested in [jar] don't count: Fabric API carries fabric-api-base, and so do many
     * mods that don't replace it.
     */
    suspend fun alreadyInstalled(jar: File, ctx: CompatContext): InstalledMod? {
        val ids = modIndex.ownIdsOf(jar).map(::norm).toSet().ifEmpty { return null }
        return present(ctx).best { p -> p.ids.any { it in ids } }?.mod
    }

    /**
     * [extras] without the ones [jar] carries inside itself. Stores may list a library as required although the mod
     * ships it nested in its jar, as Mod Menu does with Text Placeholder API.
     */
    suspend fun notCarriedBy(jar: File, extras: List<RequiredMod>): List<RequiredMod> {
        val carried = modIndex.idsOf(jar).map(::norm).toSet()
        return extras.filter { r -> r.slug?.let(::norm) !in carried }
    }

    private class Present(val mod: InstalledMod, val ids: Set<String>)

    private suspend fun present(ctx: CompatContext): List<Present> {
        val jarIds = modIndex.modIds(ctx.instance)
        return ctx.installedMods.map { m ->
            Present(m, (jarIds[m.fileName].orEmpty() + listOfNotNull(m.metadata?.modId)).map(::norm).toSet())
        }
    }

    private fun List<Present>.best(match: (Present) -> Boolean): Present? =
        filter(match).let { found -> found.firstOrNull { it.mod.enabled } ?: found.firstOrNull() }

    private fun required(meta: ModMetadata) =
        meta.dependencies.filter { it.kind == DependencyKind.REQUIRED }.mapNotNull { it.projectId }

    private fun ModProject.fits(ctx: CompatContext) =
        loaders.isEmpty() || ctx.instance.loader.runsModsFor(loaders, ctx.instance.minecraftVersion)

    // Store slugs use dashes where jar ids often use underscores (fabric-api vs fabric_api).
    private fun norm(id: String) = id.lowercase().replace('_', '-')

    private companion object {
        const val MAX = 16

        /** Modrinth's Iris and Oculus, in the order they're offered. */
        val SHADER_LOADERS = listOf("YL57xq9U", "GchcoXML")
        val SHADER_MOD_IDS = setOf("iris", "oculus", "optifine")
    }
}
