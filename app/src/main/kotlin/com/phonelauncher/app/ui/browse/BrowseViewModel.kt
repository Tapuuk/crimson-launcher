package com.phonelauncher.app.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.domain.CompatContexts
import com.phonelauncher.app.domain.ContentBatch
import com.phonelauncher.app.domain.ContentDownloads
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.domain.DataPackTargets
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.content.http.SiteBusyException
import com.phonelauncher.app.domain.ModVerdicts
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.domain.dependenciesFirst
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.domain.toMetadata
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.ContentCategory
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.SearchFilter
import com.phonelauncher.core.model.SearchSort
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.VersionRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BrowseItem(val project: ModProject, val verdict: CompatVerdict, val installed: Boolean)

/** A selected project and the version Download installs; [versions] is empty when none fits the instance. */
data class ReviewEntry(val project: ModProject, val versions: List<ModMetadata>, val chosenId: String?) {
    val chosen: ModMetadata? get() = versions.firstOrNull { it.versionId == chosenId } ?: versions.firstOrNull()
}

data class Review(
    val loading: Boolean = true,
    val entries: List<ReviewEntry> = emptyList(),
    /** Required mods the chosen versions bring along that the instance doesn't have yet. */
    val dependencies: List<RequiredMod> = emptyList(),
    val failed: Boolean = false,
    /** Shader packs were chosen, and the instance has no shader loader and none can be offered. */
    val noShaderLoader: Boolean = false,
) {
    /** Each mod comes after the ones it requires: it's scanned against what's installed, so it has to find them in place. */
    val downloads: List<RequiredMod> get() =
        dependenciesFirst(entries.mapNotNull { e -> e.chosen?.let { RequiredMod(e.project.title, it.copy(projectTitle = e.project.title, iconUrl = it.iconUrl ?: e.project.iconUrl)) } } + dependencies)
}

data class BrowseUiState(
    val type: ProjectType = ProjectType.MOD,
    /** Null when browsing modpacks, which become a new instance. */
    val instanceId: String? = null,
    val instance: Instance? = null,
    val query: String = "",
    val onlyWorks: Boolean = true,
    val loading: Boolean = true,
    val error: Boolean = false,
    /** Set with [error] when the site rate-limits for longer than is worth waiting: minutes until it takes searches again. */
    val busyMinutes: Int? = null,
    val all: List<BrowseItem> = emptyList(),
    val sources: List<ModSource> = listOf(ModSource.MODRINTH),
    val source: ModSource = ModSource.MODRINTH,
    /** What the source's search can filter and sort on. */
    val filters: Set<SearchFilter> = SearchFilter.entries.toSet(),
    val sort: SearchSort = SearchSort.RELEVANCE,
    val categories: List<ContentCategory> = emptyList(),
    val categoriesLoading: Boolean = false,
    val chosenCategories: Set<String> = emptySet(),
    /** Modpack filters; an instance sets its own version and loader. */
    val gameVersion: String? = null,
    val loader: Loader? = null,
    val gameVersions: List<String> = emptyList(),
    val selected: List<BrowseItem> = emptyList(),
    val review: Review? = null,
    val batch: ContentBatch? = null,
    /** The search has results past the ones listed. */
    val canLoadMore: Boolean = false,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    /** Where chosen data packs can go; null until loaded, and for other types. */
    val dataPackTargets: List<DataPackTarget>? = null,
    val dataPackTarget: DataPackTarget? = null,
) {
    val modpacks: Boolean get() = type == ProjectType.MODPACK
    val visible: List<BrowseItem> get() = if (onlyWorks && !modpacks) all.filter { fits(it) } else all
    val hiddenCount: Int get() = all.size - visible.size

    // Pack checks only ever find rule or history problems, so an unknown pack still counts as fitting.
    private fun fits(item: BrowseItem) = when (type) {
        ProjectType.MOD -> item.verdict.level == Level.WORKS
        else -> item.verdict.level != Level.BROKEN && item.verdict.level != Level.RISKY
    }

    fun isSelected(projectId: String) = selected.any { it.project.projectId == projectId }
}

@OptIn(FlowPreview::class)
@HiltViewModel(assistedFactory = BrowseViewModel.Factory::class)
class BrowseViewModel @AssistedInject constructor(
    @Assisted val instanceId: String?,
    @Assisted val type: ProjectType,
    @Assisted startSource: ModSource?,
    private val instances: InstanceRepository,
    private val sources: ModSources,
    private val compat: CompatChecker,
    private val contexts: CompatContexts,
    private val settings: SettingsRepository,
    private val downloads: ContentDownloads,
    private val modIndex: ModIndex,
    private val versions: VersionRepository,
    private val dataPackTargets: DataPackTargets? = null,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(instanceId: String?, type: ProjectType, source: ModSource?): BrowseViewModel
    }

    private val verdicts = ModVerdicts(compat)

    /** Search-hit verdicts by source and project; they change only when the installed mods do. */
    private val hitVerdicts = HashMap<String, CompatVerdict>()
    private var lastInstalledSig: Set<String> = emptySet()
    private val initialSource = startSource ?: sources.sourcesFor(type).first()
    private val initialRepo = sources.of(initialSource)
    private val initialCategories = initialRepo.cachedCategories(type)
    private val _state = MutableStateFlow(
        BrowseUiState(
            type = type,
            instanceId = instanceId,
            sources = if (startSource != null) listOf(startSource) else sources.sourcesFor(type),
            source = initialSource,
            filters = initialRepo.filters,
            categories = initialCategories,
            categoriesLoading = SearchFilter.CATEGORIES in initialRepo.filters && initialCategories.isEmpty(),
        ),
    )
    val state: StateFlow<BrowseUiState> = _state.asStateFlow()
    private val query = MutableStateFlow("")
    private val retry = MutableStateFlow(0)
    private var reviewJob: Job? = null
    private var moreJob: Job? = null
    private var refreshJob: Job? = null

    /** The search the list shows, and the offset of its next page: hits returned so far, before duplicates are dropped. */
    private var shown: ModSearchQuery? = null
    private var nextOffset = 0

    init {
        viewModelScope.launch {
            val only = settings.settings.first().onlyShowWorks
            _state.update { it.copy(onlyWorks = only, instance = instanceId?.let { id -> instances.get(id) }) }
            combine(query.debounce(300), retry) { q, _ -> q }.collectLatest { search(it) }
        }
        loadCategories()
        if (instanceId == null) loadGameVersions()
        if (instanceId != null) {
            viewModelScope.launch {
                downloads.batches.collect { b ->
                    val batch = b[instanceId]
                    val running = _state.value.batch?.finished == false
                    _state.update { it.copy(batch = batch) }
                    if (running && batch?.finished != false) {
                        refreshInstalled(clearCaches = true)
                    }
                }
            }
        }
    }

    fun setQuery(text: String) {
        _state.update { it.copy(query = text) }
        query.value = text
    }

    fun setOnlyWorks(on: Boolean) {
        _state.update { it.copy(onlyWorks = on) }
        viewModelScope.launch { settings.update { it.copy(onlyShowWorks = on) } }
    }

    fun setSource(source: ModSource) {
        if (source == _state.value.source) return
        val repo = sources.of(source)
        val cached = repo.cachedCategories(type)
        _state.update {
            it.copy(
                source = source,
                filters = repo.filters,
                all = emptyList(),
                categories = cached,
                categoriesLoading = SearchFilter.CATEGORIES in repo.filters && cached.isEmpty(),
                chosenCategories = emptySet(),
            )
        }
        loadCategories()
        retry.value++
    }

    fun setSort(sort: SearchSort) = research { it.copy(sort = sort) }

    fun toggleCategory(id: String) = research {
        it.copy(chosenCategories = if (id in it.chosenCategories) it.chosenCategories - id else it.chosenCategories + id)
    }

    fun clearCategories() = research { it.copy(chosenCategories = emptySet()) }

    fun setGameVersion(version: String?) = research { it.copy(gameVersion = version) }

    fun setLoader(loader: Loader?) = research { it.copy(loader = loader) }

    private fun research(change: (BrowseUiState) -> BrowseUiState) {
        val before = _state.value
        _state.update(change)
        if (_state.value != before) retry.value++
    }

    fun retry() {
        retry.value++
    }

    /** Updates installed badges and verdicts for listed results without resetting scroll or paging. */
    fun refreshInstalled(clearCaches: Boolean = false) {
        if (clearCaches) {
            hitVerdicts.clear()
            verdicts.clear()
        }
        val id = instanceId ?: return
        val s = _state.value
        if (s.all.isEmpty()) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val instance = instances.get(id) ?: return@launch
            val ctx = contexts.forInstance(instance)
            val installed = if (type == ProjectType.MOD) {
                ctx.installedMods.mapNotNull { m -> m.metadata?.takeIf { it.source == s.source }?.projectId }.toSet()
            } else {
                downloads.installedPacks(instance, type)
            }
            val sig = ctx.installedMods.map { "${it.fileName}:${it.enabled}:${it.sha1}" }.toSet()
            if (sig != lastInstalledSig) {
                lastInstalledSig = sig
                hitVerdicts.clear()
                verdicts.clear()
            }
            val listed = _state.value.takeIf { it.source == s.source }?.all ?: return@launch
            val refreshed = verdictsFor(sources.of(s.source), listed.map { it.project }, ctx)
            _state.update { st ->
                if (st.source != s.source) st
                else st.copy(
                    all = st.all.map { item ->
                        item.copy(
                            verdict = refreshed[hitKey(item.project)] ?: item.verdict,
                            installed = item.project.projectId in installed,
                        )
                    },
                )
            }
        }
    }

    fun toggle(item: BrowseItem) = _state.update { s ->
        val id = item.project.projectId
        s.copy(selected = if (s.isSelected(id)) s.selected.filterNot { it.project.projectId == id } else s.selected + item)
    }

    fun clearSelection() = _state.update { it.copy(selected = emptyList(), review = null) }

    fun openReview() {
        val s = _state.value
        val instance = s.instance ?: return
        if (s.selected.isEmpty()) return
        _state.update { it.copy(review = Review()) }
        reviewJob?.cancel()
        reviewJob = viewModelScope.launch {
            try {
                if (type == ProjectType.DATAPACK) loadDataPackTargets(instance)
                val entries = coroutineScope {
                    s.selected.map { item ->
                        async {
                            val found = sources.of(item.project.source).versions(item.project.projectId, instance, type)
                            ReviewEntry(item.project, found, found.firstOrNull()?.versionId)
                        }
                    }.awaitAll()
                }
                _state.update { it.copy(review = Review(loading = true, entries = entries)) }
                resolveDependencies(entries, instance)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(review = Review(loading = false, failed = true)) }
            }
        }
    }

    fun chooseVersion(projectId: String, versionId: String) {
        val review = _state.value.review ?: return
        val instance = _state.value.instance ?: return
        val entries = review.entries.map { if (it.project.projectId == projectId) it.copy(chosenId = versionId) else it }
        _state.update { it.copy(review = review.copy(loading = true, entries = entries)) }
        reviewJob?.cancel()
        reviewJob = viewModelScope.launch {
            try {
                resolveDependencies(entries, instance)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(review = it.review?.copy(loading = false, failed = true)) }
            }
        }
    }

    /** Mods bring their required mods along; ones already selected, or required twice, are listed once. */
    private suspend fun resolveDependencies(entries: List<ReviewEntry>, instance: Instance) {
        val shaderLoader = if (type == ProjectType.SHADER && entries.any { it.chosen != null }) {
            try {
                RequiredMods(sources.of(ModSource.MODRINTH), modIndex).shaderLoader(contexts.forInstance(instance))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val deps = when (type) {
            ProjectType.MOD -> {
                val ctx = contexts.forInstance(instance)
                val chosen = entries.map { it.project.projectId }.toSet()
                entries.mapNotNull { it.chosen }.flatMap { RequiredMods(sources.of(it.source), modIndex).resolve(it, ctx) }
                    .filter { d -> d.meta?.projectId !in chosen }
                    .distinctBy { it.meta?.projectId ?: it.turnOn }
            }
            else -> shaderLoader.orEmpty()
        }
        val review = Review(loading = false, entries = entries, dependencies = deps, noShaderLoader = shaderLoader?.isEmpty() == true)
        _state.update { it.copy(review = review) }
    }

    private suspend fun loadDataPackTargets(instance: Instance) {
        val targets = dataPackTargets?.of(instance).orEmpty()
        _state.update { s -> s.copy(dataPackTargets = targets, dataPackTarget = s.dataPackTarget?.takeIf { it in targets } ?: dataPackTargets?.preferred(instance.id, targets)) }
    }

    /** Catches worlds made or deleted since the sheet opened. */
    fun refreshDataPackTargets() {
        val instance = _state.value.instance ?: return
        viewModelScope.launch { loadDataPackTargets(instance) }
    }

    fun chooseDataPackTarget(target: DataPackTarget) {
        instanceId?.let { dataPackTargets?.pick(it, target) }
        _state.update { it.copy(dataPackTarget = target) }
    }

    fun closeReview() {
        reviewJob?.cancel()
        _state.update { it.copy(review = null) }
    }

    /** Starts the downloads; the selection clears once they are queued. */
    fun download() {
        val s = _state.value
        val instance = s.instance ?: return
        val review = s.review ?: return
        if (review.loading || review.downloads.isEmpty()) return
        val target = s.dataPackTarget
        if (type == ProjectType.DATAPACK && target == null) return
        if (downloads.start(instance, review.downloads, target?.let(DataPackTargets::folder))) {
            _state.update { it.copy(selected = emptyList()) }
        }
    }

    fun dismissBatch() {
        instanceId?.let(downloads::dismiss)
    }

    private fun loadCategories() {
        val source = _state.value.source
        val repo = sources.of(source)
        if (SearchFilter.CATEGORIES !in repo.filters) {
            _state.update { if (it.source == source) it.copy(categories = emptyList(), categoriesLoading = false) else it }
            return
        }
        val cached = repo.cachedCategories(type)
        if (cached.isNotEmpty()) {
            _state.update { if (it.source == source) it.copy(categories = cached, categoriesLoading = false) else it }
            return
        }
        _state.update { if (it.source == source) it.copy(categoriesLoading = true) else it }
        viewModelScope.launch {
            val found = try {
                repo.categories(type)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { if (it.source == source) it.copy(categories = found, categoriesLoading = false) else it }
        }
    }

    private fun loadGameVersions() {
        viewModelScope.launch {
            val found = try {
                versions.minecraftVersions(includeSnapshots = false).map { it.id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { it.copy(gameVersions = found) }
        }
    }

    private suspend fun search(text: String) {
        moreJob?.cancel()
        refreshJob?.cancel()
        val instance = instanceId?.let { instances.get(it) ?: return }
        _state.update { it.copy(loading = true, error = false, busyMinutes = null, loadingMore = false, moreFailed = false) }
        try {
            val s = _state.value
            val query = ModSearchQuery(
                text = text,
                type = type,
                minecraftVersion = instance?.minecraftVersion ?: s.gameVersion,
                loader = (instance?.loader ?: s.loader)?.takeIf { it != Loader.VANILLA },
                categories = s.chosenCategories.toList(),
                sort = s.sort,
            )
            shown = null
            val repo = sources.of(s.source)
            val page = repo.search(query)
            val items = items(repo, page, s.source, instance)
            shown = query
            nextOffset = page.hits.size
            _state.update { it.copy(loading = false, all = items.distinctBy { i -> i.project.projectId }, instance = instance, canLoadMore = hasMore(query, page)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SiteBusyException) {
            _state.update { it.copy(loading = false, error = true, busyMinutes = e.waitMinutes, canLoadMore = false) }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = true, canLoadMore = false) }
        }
    }

    /** The next page of the shown search; ignored once the search changes, and projects already listed aren't listed twice. */
    fun loadMore() {
        val s = _state.value
        val query = shown ?: return
        if (!s.canLoadMore || s.loading || moreJob?.isActive == true) return
        moreJob = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true, moreFailed = false) }
            try {
                val repo = sources.of(s.source)
                // A page of results already listed adds no rows, so nothing on screen would ask for the next one.
                do {
                    val offset = nextOffset
                    val page = repo.search(query.copy(offset = offset))
                    val items = items(repo, page, s.source, s.instance)
                    if (shown !== query) return@launch
                    nextOffset = offset + page.hits.size
                    val more = hasMore(query.copy(offset = offset), page)
                    var addedAny = false
                    _state.update { st ->
                        val listed = st.all.map { it.project.projectId }.toSet()
                        val added = items.filter { it.project.projectId !in listed }.distinctBy { it.project.projectId }
                        addedAny = added.isNotEmpty()
                        st.copy(all = st.all + added, loadingMore = more && !addedAny, canLoadMore = more, moreFailed = false)
                    }
                } while (more && !addedAny)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (shown === query) _state.update { it.copy(loadingMore = false, moreFailed = true) }
            }
        }
    }

    private fun hasMore(query: ModSearchQuery, page: ModSearchPage): Boolean {
        val next = query.offset + page.hits.size
        return page.hits.isNotEmpty() && next < page.totalHits && next + query.limit <= MAX_RESULTS
    }

    private suspend fun items(repo: ModRepository, page: ModSearchPage, source: ModSource, instance: Instance?): List<BrowseItem> {
        if (instance == null) return page.hits.map { BrowseItem(it, CompatVerdict.UNKNOWN, installed = false) }
        val ctx = contexts.forInstance(instance)
        val installed = if (type == ProjectType.MOD) {
            ctx.installedMods.mapNotNull { m -> m.metadata?.takeIf { it.source == source }?.projectId }.toSet()
        } else {
            downloads.installedPacks(instance, type)
        }
        val installedSig = ctx.installedMods.map { "${it.fileName}:${it.enabled}:${it.sha1}" }.toSet()
        if (installedSig != lastInstalledSig) {
            lastInstalledSig = installedSig
            hitVerdicts.clear()
            verdicts.clear()
        }
        val cached = verdictsFor(repo, page.hits, ctx)
        return page.hits.map { p -> BrowseItem(p, cached[hitKey(p)] ?: CompatVerdict.UNKNOWN, p.projectId in installed) }
    }

    private suspend fun verdictsFor(repo: ModRepository, projects: List<ModProject>, ctx: CompatContext): Map<String, CompatVerdict> {
        val cached = HashMap<String, CompatVerdict>(projects.size)
        val missing = mutableListOf<ModProject>()
        for (p in projects) {
            val v = hitVerdicts[hitKey(p)]
            if (v != null) cached[hitKey(p)] = v else missing.add(p)
        }
        if (missing.isNotEmpty()) {
            val found = verdicts.of(repo, missing.map { it.title to metadataFor(it) }, ctx, fetchMissing = false)
            missing.zip(found).forEach { (p, v) ->
                val k = hitKey(p)
                cached[k] = v
                hitVerdicts[k] = v
            }
        }
        return cached
    }

    private fun hitKey(p: ModProject) = "${p.source}:${p.projectId}"

    private companion object {
        /** Modrinth refuses a search reaching past its 10,000th result. */
        const val MAX_RESULTS = 10_000
    }

    // A pack's search hit lists the loaders of every type the project has, which says nothing about the pack.
    private fun metadataFor(project: ModProject): ModMetadata = when (type) {
        ProjectType.MOD -> project.toMetadata()
        else -> project.toMetadata().copy(projectType = type, loaders = emptySet(), gameVersions = emptyList())
    }
}
