package com.phonelauncher.app.ui.home

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.icons.InstanceIconChanger
import com.phonelauncher.app.work.RunningInstalls
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.HomeSort
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AuthError
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.SavedIcon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.Collator
import javax.inject.Inject

data class InstanceCard(val instance: Instance)

/** Home's group chip: every instance, the ungrouped ones, or one group. */
sealed interface GroupFilter {
    data object All : GroupFilter
    data object Ungrouped : GroupFilter
    data class Named(val name: String) : GroupFilter
}

/** The cards Home shows for [sort], [query] and [group], out of [all]. A group that no longer exists shows everything. */
fun homeCards(all: List<InstanceCard>, sort: HomeSort, query: String, group: GroupFilter): List<InstanceCard> {
    val q = query.trim()
    val shown = all.filter { c ->
        val i = c.instance
        val inGroup = when (group) {
            GroupFilter.All -> true
            GroupFilter.Ungrouped -> i.settings.group == null
            is GroupFilter.Named -> i.settings.group == group.name
        }
        inGroup && (q.isEmpty() || i.name.contains(q, ignoreCase = true) || i.minecraftVersion.contains(q, ignoreCase = true))
    }
    val names = Collator.getInstance()
    return when (sort) {
        HomeSort.LAST_PLAYED -> shown.sortedByDescending { it.instance.lastPlayedEpochMs ?: it.instance.createdAtEpochMs }
        HomeSort.NAME -> shown.sortedWith(compareBy(names) { it.instance.name })
        HomeSort.CREATED -> shown.sortedByDescending { it.instance.createdAtEpochMs }
        HomeSort.PLAY_TIME -> shown.sortedWith(compareByDescending<InstanceCard> { it.instance.playTimeMs }.thenBy(names) { it.instance.name })
    }
}

/** A group's header and cards on Home. [key] is the group name, "" for the ungrouped instances. */
data class HomeSection(val key: String, val cards: List<InstanceCard>, val collapsed: Boolean)

/**
 * Prism's group headers: one section per group in [groups] order, ungrouped last, while every group shows. Empty when
 * there are no groups or one group is picked. A search opens collapsed groups so its matches stay in sight.
 */
fun homeSections(shown: List<InstanceCard>, groups: List<String>, group: GroupFilter, collapsed: Set<String>, searching: Boolean): List<HomeSection> {
    if (groups.isEmpty() || group != GroupFilter.All) return emptyList()
    val byGroup = shown.groupBy { it.instance.settings.group.orEmpty() }
    return (groups + "").mapNotNull { key -> byGroup[key]?.let { HomeSection(key, it, !searching && key in collapsed) } }
}

/** Group names in [all], sorted for the chips. */
fun homeGroups(all: List<InstanceCard>): List<String> =
    all.mapNotNull { it.instance.settings.group }.distinct().sortedWith(Collator.getInstance())

data class HomeUiState(
    val loading: Boolean = true,
    val error: Boolean = false,
    /** The instances that pass the search and group chip, in the chosen order. */
    val cards: List<InstanceCard> = emptyList(),
    /** [cards] under group headers; empty shows them as one grid. */
    val sections: List<HomeSection> = emptyList(),
    /** How many instances there are before filtering. */
    val total: Int = 0,
    val groups: List<String> = emptyList(),
    val hasUngrouped: Boolean = false,
    val query: String = "",
    val group: GroupFilter = GroupFilter.All,
    val sort: HomeSort = HomeSort.LAST_PLAYED,
    val selectedId: String? = null,
    /** The selected instance, kept while the search or group chip hides it so the open detail pane stays. */
    val selected: InstanceCard? = null,
    val account: Account? = null,
    val accounts: List<Account> = emptyList(),
    val launch: LaunchState = LaunchState.Idle,
    /** Games still downloading, with their progress when the worker has reported some. */
    val installing: Map<String, InstallProgress?> = emptyMap(),
    /** The selected instance's play time, the same total its page shows. */
    val selectedPlayedMs: Long = 0,
) {
    val selectedInstalling: Boolean get() = selectedId != null && selectedId in installing
    val showSearch: Boolean get() = total > SEARCH_FROM
}

/** Search appears once Home has more instances than this. */
const val SEARCH_FROM = 6

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val instances: InstanceRepository,
    private val accounts: AccountManager,
    private val launcher: LaunchController,
    installs: RunningInstalls,
    private val icons: InstanceIconChanger,
    private val settings: SettingsRepository,
    private val saved: SavedStateHandle = SavedStateHandle(),
    modSources: ModSources = ModSources(emptyList()),
) : ViewModel() {
    val packSources: List<ModSource> = modSources.packSources

    private val selection = saved.getStateFlow<String?>(SELECTED_KEY, null)
    private val refreshTick = MutableStateFlow(0)

    /** Null when the game list itself couldn't be read; a refresh starts over. */
    private val cards: Flow<List<InstanceCard>?> = refreshTick.flatMapLatest {
        instances.instances()
            .mapLatest<List<Instance>, List<InstanceCard>?> { list ->
                list.map(::InstanceCard)
            }
            .catch { emit(null) }
    }

    private val _iconFailed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Fires when a picked image couldn't be used as an icon. */
    val iconFailed: SharedFlow<Unit> = _iconFailed

    // Not saved: a search shouldn't outlive the process.
    private val query = MutableStateFlow("")
    /** null is every group, "" the ungrouped instances, else a group name. */
    private val groupKey = saved.getStateFlow<String?>(GROUP_KEY, null)
    private val homePrefs = settings.settings.map { it.homeSort to it.collapsedGroups }.distinctUntilChanged()

    private class View(
        val all: List<InstanceCard>?,
        val shown: List<InstanceCard>,
        val sections: List<HomeSection>,
        val groups: List<String>,
        val group: GroupFilter,
        val sort: HomeSort,
        val query: String,
    )

    private val view: Flow<View> = combine(cards, homePrefs, query, groupKey) { all, (s, collapsed), typed, key ->
        val list = all.orEmpty()
        val groups = homeGroups(list)
        val group = when {
            key == null -> GroupFilter.All
            key.isEmpty() && list.any { it.instance.settings.group == null } -> GroupFilter.Ungrouped
            key in groups -> GroupFilter.Named(key)
            else -> GroupFilter.All
        }
        // The chip for an emptied group is gone, so its filter is dropped rather than coming back with the group.
        if (all != null && key != null && group == GroupFilter.All) saved[GROUP_KEY] = null
        // The search field only shows past SEARCH_FROM instances; below that a leftover search would hide cards with no way to clear it.
        val q = if (list.size > SEARCH_FROM) typed else ""
        if (all != null && q != typed) query.value = ""
        val shown = homeCards(list, s, q, group)
        View(all, shown, homeSections(shown, groups, group, collapsed, searching = q.isNotBlank()), groups, group, s, q)
    }

    private val background = installs.runningInstances()

    private val who = combine(accounts.active, accounts.accounts, ::Pair)

    /** Filtering never moves the selection; it falls back to the first card only when the instance is gone. */
    val state: StateFlow<HomeUiState> = combine(view, selection, who, launcher.state, background) { v, rawSel, (account, accountList), launch, installing ->
        val cardsOrNull = v.all
        val sel = rawSel?.takeIf { id -> cardsOrNull.orEmpty().any { it.instance.id == id } }
            ?: v.shown.firstOrNull()?.instance?.id
        val selectedCard = cardsOrNull?.firstOrNull { it.instance.id == sel }
        HomeUiState(
            installing = installing,
            loading = false,
            error = cardsOrNull == null,
            cards = v.shown,
            sections = v.sections,
            total = cardsOrNull.orEmpty().size,
            groups = v.groups,
            hasUngrouped = cardsOrNull.orEmpty().any { it.instance.settings.group == null },
            query = v.query,
            group = v.group,
            sort = v.sort,
            selectedId = sel,
            selected = selectedCard,
            account = account,
            accounts = accountList,
            launch = launch,
            selectedPlayedMs = selectedCard?.instance?.playTimeMs ?: 0,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun select(id: String) {
        saved[SELECTED_KEY] = id
    }

    fun refresh() {
        refreshTick.value++
    }

    fun setQuery(text: String) {
        query.value = text
    }

    fun setGroupFilter(filter: GroupFilter) {
        saved[GROUP_KEY] = when (filter) {
            GroupFilter.All -> null
            GroupFilter.Ungrouped -> ""
            is GroupFilter.Named -> filter.name
        }
    }

    fun setSort(sort: HomeSort) {
        viewModelScope.launch { settings.update { it.copy(homeSort = sort) } }
    }

    /** Collapses or opens a group header; [key] is the group name, "" for the ungrouped instances. */
    fun toggleGroup(key: String) {
        viewModelScope.launch {
            settings.update { s ->
                val next = if (key in s.collapsedGroups) s.collapsedGroups - key else s.collapsedGroups + key
                s.copy(collapsedGroups = next)
            }
        }
    }

    /** Moves the instance to [group]; a blank name takes it out of its group. */
    fun setGroup(id: String, group: String?) {
        val name = groupName(group, state.value.groups)
        viewModelScope.launch { instances.edit(id) { it.copy(settings = it.settings.copy(group = name)) } }
    }

    /** An account removed meanwhile can't become the default; the menu keeps showing the one that is. */
    fun setAccount(id: String) {
        viewModelScope.launch {
            try {
                accounts.setActive(id)
            } catch (_: AuthError) {
            }
        }
    }

    fun play() {
        state.value.selectedId?.let(::launch)
    }

    fun launch(id: String) {
        if (id !in state.value.installing) launcher.play(id)
    }

    val savedIcons: StateFlow<List<SavedIcon>> = icons.savedIcons
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refreshSavedIcons() {
        viewModelScope.launch { icons.refreshSaved() }
    }

    fun savedIconKeyForLegacy(id: String): String? = icons.savedKeyForLegacy(id)

    fun deleteSavedIcon(key: String) {
        viewModelScope.launch { icons.deleteSaved(key) }
    }

    fun setIcon(id: String, key: String) {
        viewModelScope.launch { icons.set(id, key) }
    }

    fun setIconImage(id: String, uri: Uri) {
        viewModelScope.launch { if (!icons.setImage(id, uri)) _iconFailed.tryEmit(Unit) }
    }

    fun setIconFrame(id: String, frame: com.phonelauncher.core.model.IconFrame?) {
        viewModelScope.launch { icons.setFrame(id, frame) }
    }
}

private const val SELECTED_KEY = "selectedInstance"
private const val GROUP_KEY = "group"

/** Longest group name; longer ones are cut. */
const val GROUP_NAME_MAX = 32

/** [name] trimmed and cut to [GROUP_NAME_MAX], spelled like the group in [existing] it matches ignoring case; blank is no group. */
fun groupName(name: String?, existing: List<String>): String? {
    val clean = name?.trim()?.take(GROUP_NAME_MAX)?.trim()?.ifEmpty { null } ?: return null
    return existing.firstOrNull { it.equals(clean, ignoreCase = true) } ?: clean
}

/** How Home names [account] to TalkBack, taking its name as the only argument. */
@StringRes
fun accountLine(account: Account): Int = when {
    account.isOffline -> R.string.home_playing_offline
    account.isDemo -> R.string.home_signed_in_demo
    else -> R.string.home_signed_in
}
