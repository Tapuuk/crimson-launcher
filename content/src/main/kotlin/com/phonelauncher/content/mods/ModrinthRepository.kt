package com.phonelauncher.content.mods

import com.phonelauncher.core.model.ContentCategory
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.runsModsFor
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SearchSort
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModrinthRepository @Inject constructor(private val api: ModrinthApi) : ModRepository {
    override val source: ModSource = ModSource.MODRINTH
    @Volatile private var cachedTags: List<ModrinthApi.CategoryTag>? = null

    override suspend fun search(query: ModSearchQuery): ModSearchPage {
        val response = api.search(query.text, facets(query), query.offset, query.limit, sortIndex(query.sort))
        val deps = dependenciesOf(response.hits)
        val hits = response.hits.map { hit -> toProject(hit).copy(dependencies = deps[hit.projectId].orEmpty()) }
        return ModSearchPage(hits, response.offset, response.totalHits)
    }

    /** Search results stay usable without dependencies, so a failed lookup leaves them out. */
    private suspend fun dependenciesOf(hits: List<ModrinthApi.SearchHit>): Map<String, List<ModDependency>> {
        val ids = hits.mapNotNull { it.latestVersion }
        if (ids.isEmpty()) return emptyMap()
        val versions = try {
            api.versions(ids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return emptyMap()
        }
        return versions.associate { it.projectId to dependencies(it) }
    }

    override suspend fun project(projectId: String): ModProject = api.project(projectId).let { p ->
        ModProject(
            source = source,
            projectId = p.id,
            slug = p.slug ?: p.id,
            title = p.title,
            description = p.description,
            author = null,
            downloads = p.downloads,
            iconUrl = p.iconUrl,
            categories = p.categories,
            loaders = p.loaders.mapNotNull(::loaderOf).toSet(),
            gameVersions = p.gameVersions,
        )
    }

    override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> {
        val type = api.project(projectId).projectType?.let(::projectTypeNamed)
        val loaders = loaderNames(instance.loader, instance.minecraftVersion).orEmpty() + PACK_LOADERS
        val versions = api.projectVersions(projectId, listOf(instance.minecraftVersion), loaders)
        val borrowed = borrowedLoader(instance)
        val own = instance.loader.name.lowercase()
        // A Forge build is offered on NeoForge only when the project has no NeoForge build at all.
        val kept = if (borrowed != null && versions.any { own in it.loaders }) versions.filter { own in it.loaders || borrowed !in it.loaders } else versions
        return kept.sortedByDescending { it.datePublished.orEmpty() }.mapNotNull { toMetadata(it, type) }
    }

    override suspend fun versions(projectId: String, instance: Instance, type: ProjectType): List<ModMetadata> {
        val loaders = when (type) {
            ProjectType.MOD -> return versions(projectId, instance).map { it.copy(projectType = type) }
            ProjectType.RESOURCEPACK -> listOf("minecraft")
            ProjectType.SHADER -> LOADED_SHADERS
            ProjectType.DATAPACK -> listOf("datapack")
            ProjectType.MODPACK -> loaderNames(instance.loader, instance.minecraftVersion)
        }
        return api.projectVersions(projectId, listOf(instance.minecraftVersion), loaders)
            .sortedByDescending { it.datePublished.orEmpty() }
            .mapNotNull { toMetadata(it, type) }
    }

    override suspend fun modpackVersions(projectId: String): List<ModMetadata> =
        api.projectVersions(projectId, null, null)
            .sortedByDescending { it.datePublished.orEmpty() }
            .mapNotNull { toMetadata(it, ProjectType.MODPACK) }

    override fun cachedCategories(type: ProjectType): List<ContentCategory> =
        cachedTags?.let { filterCategories(it, type) }.orEmpty()

    /** Modrinth lists data packs under the mod categories. */
    override suspend fun categories(type: ProjectType): List<ContentCategory> {
        val tags = cachedTags ?: api.categories().also { if (it.isNotEmpty()) cachedTags = it }
        return filterCategories(tags, type)
    }

    private fun filterCategories(tags: List<ModrinthApi.CategoryTag>, type: ProjectType): List<ContentCategory> {
        val wanted = projectType(if (type == ProjectType.DATAPACK) ProjectType.MOD else type)
        return tags
            .filter { it.projectType == wanted && it.header == "categories" }
            .map { ContentCategory(it.name, categoryName(it.name)) }
            .sortedBy { it.name }
    }

    /** Betas and alphas are offered only in place of a beta or alpha; a release gets the newest newer release. */
    override suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = latest(sha1s, instance, null, null)

    override suspend fun updatesKeepingLoader(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> {
        val installed = api.versionsForHashes(sha1s.distinct(), "sha1")
        val byLoaders = installed.entries
            .groupBy({ e -> e.value.loaders.filter { loaderOf(it) != null }.sorted() }, { it.key })
            .filterKeys { it.isNotEmpty() }
        val out = HashMap<String, ModMetadata>()
        for ((loaders, hashes) in byLoaders) out += latest(hashes, instance, loaders, ProjectType.MOD)
        return out
    }

    override suspend fun updates(sha1s: List<String>, instance: Instance, type: ProjectType): Map<String, ModMetadata> = when (type) {
        ProjectType.MOD -> updates(sha1s, instance)
        ProjectType.RESOURCEPACK -> latest(sha1s, instance, listOf("minecraft"), type)
        ProjectType.SHADER -> latest(sha1s, instance, LOADED_SHADERS, type)
        ProjectType.DATAPACK -> latest(sha1s, instance, listOf("datapack"), type)
        ProjectType.MODPACK -> emptyMap()
    }

    /** [packLoaders] are the fixed loaders of a pack type; null for mods, which follow the instance's loader. */
    private suspend fun latest(sha1s: List<String>, instance: Instance, packLoaders: List<String>?, type: ProjectType?): Map<String, ModMetadata> {
        val gameVersions = listOf(instance.minecraftVersion)
        val known = sha1s.map(String::lowercase).toSet()
        val borrowed = if (packLoaders == null) borrowedLoader(instance) else null
        val loadersFor = HashMap<String, List<String>>()
        suspend fun newest(hashes: List<String>, loaders: List<String>): Map<String, ModrinthApi.Version> {
            if (hashes.isEmpty()) return emptyMap()
            hashes.forEach { loadersFor[it] = loaders }
            return api.latestForHashes(hashes = hashes, algorithm = "sha1", loaders = loaders, gameVersions = gameVersions)
                .filterValues { v -> v.files.none { f -> f.hashes["sha1"]?.lowercase() in known } && (borrowed == null || v.loaders.any { it in loaders }) }
        }
        val latest = if (borrowed == null) {
            newest(sha1s.distinct(), packLoaders ?: loaderNames(instance.loader, instance.minecraftVersion) ?: listOf("minecraft")).toMutableMap()
        } else {
            // A NeoForge jar only moves to a newer NeoForge build; a Forge jar takes a NeoForge build first, then a Forge one.
            val own = newest(sha1s.distinct(), listOf(instance.loader.name.lowercase())).toMutableMap()
            val rest = sha1s.distinct().filter { it !in own }
            val forgeJars = if (rest.isEmpty()) emptyList() else api.versionsForHashes(rest, "sha1").filterValues { it.loaders.isNotEmpty() && borrowed in it.loaders && instance.loader.name.lowercase() !in it.loaders }.keys.toList()
            own.apply { putAll(newest(forgeJars, listOf(borrowed))) }
        }
        val prereleases = latest.filterValues { !it.isRelease }.keys
        if (prereleases.isNotEmpty()) {
            val installed = api.versionsForHashes(prereleases.toList(), "sha1")
            for (hash in prereleases) {
                val mine = installed[hash]
                if (mine != null && !mine.isRelease) continue
                val since = mine?.datePublished.orEmpty()
                val release = api.projectVersions(latest.getValue(hash).projectId, gameVersions, loadersFor.getValue(hash))
                    .filter { it.isRelease && it.datePublished.orEmpty() > since && it.files.none { f -> f.hashes["sha1"]?.lowercase() in known } }
                    .maxByOrNull { it.datePublished.orEmpty() }
                if (release == null) latest.remove(hash) else latest[hash] = release
            }
        }
        return latest.mapNotNull { (hash, v) -> toMetadata(v, type)?.let { hash to it } }.toMap()
    }

    private val ModrinthApi.Version.isRelease get() = versionType == null || versionType == "release"

    /** The other loader whose builds [instance] can run as a fallback: Forge on NeoForge 1.20.1. */
    private fun borrowedLoader(instance: Instance): String? =
        "forge".takeIf { instance.loader == Loader.NEOFORGE && instance.loader.runsModsFor(setOf(Loader.FORGE), instance.minecraftVersion) }

    companion object {
        /** Modrinth lists resource packs under loader "minecraft" and shaders under their shader loader. */
        private val SHADER_LOADERS = setOf("iris", "optifine", "canvas", "vanilla")
        val PACK_LOADERS = listOf("minecraft") + SHADER_LOADERS

        /** Shader builds the launcher can run: through Iris (or Oculus, its Forge port) or OptiFine. */
        private val LOADED_SHADERS = listOf("iris", "optifine")

        /** Data packs get no loader or game-version check, so their metadata carries no game versions. */
        fun isDataPack(loaders: List<String>) = loaders.isNotEmpty() && loaders.all { it.equals("datapack", ignoreCase = true) }

        fun projectTypeNamed(name: String): ProjectType? = ProjectType.entries.firstOrNull { projectType(it) == name }

        /** Guess for versions fetched without their project, e.g. from a hash lookup. */
        fun projectTypeOf(loaders: List<String>): ProjectType? {
            val names = loaders.map { it.lowercase() }.toSet()
            return when {
                names.any { loaderOf(it) != null } -> ProjectType.MOD
                names.any { it in SHADER_LOADERS } -> ProjectType.SHADER
                "minecraft" in names -> ProjectType.RESOURCEPACK
                else -> null
            }
        }

        fun facets(query: ModSearchQuery): List<List<String>> = buildList {
            add(listOf("project_type:${projectType(query.type)}"))
            query.minecraftVersion?.let { add(listOf("versions:$it")) }
            if (query.type == ProjectType.MOD || query.type == ProjectType.MODPACK) {
                query.loader?.let { loaderNames(it, query.minecraftVersion) }?.let { names -> add(names.map { "categories:$it" }) }
            }
            query.categories.forEach { add(listOf("categories:$it")) }
        }

        fun projectType(type: ProjectType) = when (type) {
            ProjectType.MOD -> "mod"
            ProjectType.MODPACK -> "modpack"
            ProjectType.RESOURCEPACK -> "resourcepack"
            ProjectType.SHADER -> "shader"
            ProjectType.DATAPACK -> "datapack"
        }

        fun sortIndex(sort: SearchSort) = when (sort) {
            SearchSort.RELEVANCE -> "relevance"
            SearchSort.DOWNLOADS -> "downloads"
            SearchSort.FOLLOWS -> "follows"
            SearchSort.NEWEST -> "newest"
            SearchSort.UPDATED -> "updated"
        }

        fun categoryName(id: String) = id.replace('-', ' ').replaceFirstChar { it.uppercase() }

        /**
         * The loaders whose builds run on [loader], its own first: Quilt loads Fabric mods, and NeoForge on 1.20.1
         * loads Forge ones when [minecraft] says so.
         */
        fun loaderNames(loader: Loader, minecraft: String? = null): List<String>? = when (loader) {
            Loader.VANILLA -> null
            Loader.FABRIC -> listOf("fabric")
            Loader.QUILT -> listOf("quilt", "fabric")
            Loader.FORGE -> listOf("forge")
            Loader.NEOFORGE -> if (minecraft != null && loader.runsModsFor(setOf(Loader.FORGE), minecraft)) listOf("neoforge", "forge") else listOf("neoforge")
        }

        /** False only when the project names its loaders and none of them can load on [loader]. */
        fun runsOn(projectLoaders: List<String>, loader: Loader, minecraft: String): Boolean {
            val loaders = projectLoaders.mapNotNull(::loaderOf).toSet()
            return loaders.isEmpty() || loader.runsModsFor(loaders, minecraft)
        }

        fun loaderOf(name: String): Loader? = when (name.lowercase()) {
            "fabric" -> Loader.FABRIC
            "quilt" -> Loader.QUILT
            "forge" -> Loader.FORGE
            "neoforge" -> Loader.NEOFORGE
            else -> null
        }

        fun dependencyKind(type: String): DependencyKind? = when (type) {
            "required" -> DependencyKind.REQUIRED
            "optional" -> DependencyKind.OPTIONAL
            "incompatible" -> DependencyKind.INCOMPATIBLE
            "embedded" -> DependencyKind.EMBEDDED
            else -> null
        }

        fun toProject(hit: ModrinthApi.SearchHit): ModProject {
            val loaders = hit.categories.mapNotNull(::loaderOf).toSet()
            return ModProject(
                source = ModSource.MODRINTH,
                projectId = hit.projectId,
                slug = hit.slug ?: hit.projectId,
                title = hit.title,
                description = hit.description,
                author = hit.author,
                downloads = hit.downloads,
                iconUrl = hit.iconUrl,
                categories = hit.categories.filter { loaderOf(it) == null },
                loaders = loaders,
                gameVersions = hit.versions,
            )
        }

        fun dependencies(v: ModrinthApi.Version): List<ModDependency> = v.dependencies.mapNotNull { d ->
            dependencyKind(d.dependencyType)?.let { ModDependency(kind = it, projectId = d.projectId, name = d.fileName) }
        }

        fun toMetadata(v: ModrinthApi.Version, type: ProjectType?): ModMetadata? {
            val file = v.files.firstOrNull { it.primary } ?: v.files.firstOrNull() ?: return null
            return ModMetadata(
                source = ModSource.MODRINTH,
                projectId = v.projectId,
                versionId = v.id,
                name = v.name ?: file.filename,
                version = v.versionNumber,
                loaders = v.loaders.mapNotNull(::loaderOf).toSet(),
                gameVersions = if (isDataPack(v.loaders)) emptyList() else v.gameVersions,
                projectType = type ?: projectTypeOf(v.loaders),
                dependencies = dependencies(v),
                fileName = file.filename,
                downloadUrl = file.url,
                sha1 = file.hashes["sha1"],
                sha512 = file.hashes["sha512"],
                sizeBytes = file.size,
            )
        }
    }
}
