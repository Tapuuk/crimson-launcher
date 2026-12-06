package com.phonelauncher.app

import androidx.lifecycle.SavedStateHandle
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.home.GroupFilter
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.home.GROUP_NAME_MAX
import com.phonelauncher.app.ui.home.InstanceCard
import com.phonelauncher.app.ui.home.groupName
import com.phonelauncher.app.ui.home.homeCards
import com.phonelauncher.app.ui.home.homeSections
import com.phonelauncher.core.model.HomeSort
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomeGroupsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun TestScope.home(w: FakeWorld, saved: SavedStateHandle = SavedStateHandle()) =
        HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings, saved)
            .also { vm -> backgroundScope.launch { vm.state.collect {} } }

    private fun card(name: String, created: Long, played: Long? = null, group: String? = null, version: String = "1.21.1", time: Long = 0) =
        InstanceCard(Instance(name, name, version, Loader.VANILLA, createdAtEpochMs = created, lastPlayedEpochMs = played, playTimeMs = time, settings = InstanceSettings(group = group)))

    private fun List<InstanceCard>.names() = map { it.instance.name }

    @Test
    fun sortsByLastPlayedNameOrCreated() {
        val all = listOf(card("beta", created = 1, played = 50), card("Alpha", created = 3), card("Éclair", created = 2, played = 10))
        assertEquals(listOf("beta", "Éclair", "Alpha"), homeCards(all, HomeSort.LAST_PLAYED, "", GroupFilter.All).names())
        assertEquals(listOf("Alpha", "beta", "Éclair"), homeCards(all, HomeSort.NAME, "", GroupFilter.All).names())
        assertEquals(listOf("Alpha", "Éclair", "beta"), homeCards(all, HomeSort.CREATED, "", GroupFilter.All).names())
    }

    @Test
    fun sortsByTimePlayedThenName() {
        val all = listOf(card("beta", created = 1, time = 5), card("Alpha", created = 2), card("Éclair", created = 3, time = 90), card("Delta", created = 4, time = 5))
        assertEquals(listOf("Éclair", "beta", "Delta", "Alpha"), homeCards(all, HomeSort.PLAY_TIME, "", GroupFilter.All).names())
    }

    @Test
    fun groupHeadersListGroupsThenUngroupedAndASearchOpensCollapsedOnes() {
        val all = listOf(card("a", 1, group = "Survival"), card("b", 2), card("c", 3, group = "Modded"), card("d", 4, group = "Modded"))
        val sections = homeSections(all, listOf("Modded", "Survival"), GroupFilter.All, setOf("Modded"), searching = false)
        assertEquals(listOf("Modded", "Survival", ""), sections.map { it.key })
        assertEquals(listOf("c", "d"), sections[0].cards.names())
        assertEquals(listOf(true, false, false), sections.map { it.collapsed })
        assertEquals(listOf(false), homeSections(all.take(3).drop(2), listOf("Modded", "Survival"), GroupFilter.All, setOf("Modded"), searching = true).map { it.collapsed })
        assertTrue("one group picked", homeSections(all, listOf("Modded"), GroupFilter.Named("Modded"), emptySet(), searching = false).isEmpty())
        assertTrue("no groups", homeSections(all.filter { it.instance.settings.group == null }, emptyList(), GroupFilter.All, emptySet(), searching = false).isEmpty())
    }

    @Test
    fun aCollapsedGroupStaysCollapsedForTheNextHome() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        vm.setGroup(FakeData.FABRIC_ID, "Modded")
        vm.setGroup(FakeData.FORGE_PACK_ID, "Modded")
        advanceUntilIdle()
        assertEquals(listOf("Modded", ""), vm.state.value.sections.map { it.key })

        vm.toggleGroup("Modded")
        advanceUntilIdle()
        assertEquals(listOf(true, false), vm.state.value.sections.map { it.collapsed })
        assertEquals(setOf("Modded"), w.settings.settings.first().collapsedGroups)
        assertEquals("the selection and launch bar keep a collapsed card", 3, vm.state.value.cards.size)

        val again = home(w)
        advanceUntilIdle()
        assertEquals(listOf(true, false), again.state.value.sections.map { it.collapsed })
        again.toggleGroup("Modded")
        advanceUntilIdle()
        assertEquals(listOf(false, false), again.state.value.sections.map { it.collapsed })
    }

    @Test
    fun searchMatchesNameOrVersionInsideTheChosenGroup() {
        val all = listOf(
            card("Skyblock", created = 1, group = "Modded", version = "1.20.1"),
            card("Survival", created = 2, version = "1.21.4"),
            card("Create SKY", created = 3, group = "Modded", version = "1.21.4"),
        )
        assertEquals(listOf("Create SKY", "Skyblock"), homeCards(all, HomeSort.NAME, " sky ", GroupFilter.All).names())
        assertEquals(listOf("Create SKY", "Survival"), homeCards(all, HomeSort.NAME, "1.21", GroupFilter.All).names())
        assertEquals(listOf("Create SKY"), homeCards(all, HomeSort.NAME, "1.21", GroupFilter.Named("Modded")).names())
        assertEquals(listOf("Survival"), homeCards(all, HomeSort.NAME, "", GroupFilter.Ungrouped).names())
    }

    @Test
    fun groupsAreSavedOnTheInstanceAndTheSortIsRemembered() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        advanceUntilIdle()
        assertTrue(vm.state.value.groups.isEmpty())

        vm.setGroup(FakeData.FABRIC_ID, "  Modded ")
        vm.setGroup(FakeData.FORGE_PACK_ID, "Modded")
        advanceUntilIdle()
        assertEquals("Modded", w.instances.get(FakeData.FABRIC_ID)!!.settings.group)
        assertEquals(listOf("Modded"), vm.state.value.groups)
        assertTrue(vm.state.value.hasUngrouped)

        vm.setGroupFilter(GroupFilter.Named("Modded"))
        advanceUntilIdle()
        assertEquals(setOf(FakeData.FABRIC_ID, FakeData.FORGE_PACK_ID), vm.state.value.cards.map { it.instance.id }.toSet())
        vm.setGroupFilter(GroupFilter.Ungrouped)
        advanceUntilIdle()
        assertEquals(listOf(FakeData.FORGE_OLD_ID), vm.state.value.cards.map { it.instance.id })
        assertEquals(FakeData.FORGE_OLD_ID, vm.state.value.selectedId)

        vm.setGroupFilter(GroupFilter.Named("Modded"))
        vm.setGroup(FakeData.FABRIC_ID, " ")
        vm.setGroup(FakeData.FORGE_PACK_ID, null)
        advanceUntilIdle()
        assertEquals(null, w.instances.get(FakeData.FABRIC_ID)!!.settings.group)
        assertEquals("an emptied group shows everything", GroupFilter.All, vm.state.value.group)
        assertEquals(3, vm.state.value.cards.size)

        vm.setSort(HomeSort.NAME)
        advanceUntilIdle()
        assertEquals(HomeSort.NAME, w.settings.settings.first().homeSort)
        val again = home(w)
        advanceUntilIdle()
        assertEquals(listOf("Big Forge pack", "Classic 1.12.2", "Fabric 1.21.4"), again.state.value.cards.names())
    }

    @Test
    fun searchShowsOnceThereAreMoreThanSixInstances() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        advanceUntilIdle()
        assertFalse(vm.state.value.showSearch)
        repeat(3) { w.instances.create("Extra $it", "1.20.1", Loader.VANILLA, null) }
        advanceUntilIdle()
        assertFalse("six is not more than six", vm.state.value.showSearch)
        w.instances.create("Extra 3", "1.20.1", Loader.VANILLA, null)
        advanceUntilIdle()
        assertTrue(vm.state.value.showSearch)

        vm.setQuery("extra 2")
        advanceUntilIdle()
        assertEquals(listOf("Extra 2"), vm.state.value.cards.names())
        vm.setQuery("1.20.1")
        advanceUntilIdle()
        assertEquals(5, vm.state.value.cards.size)
        assertEquals(7, vm.state.value.total)
    }

    @Test
    fun aSearchAppliesOnlyWhileItsFieldShows() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        advanceUntilIdle()
        vm.setQuery("fabric")
        advanceUntilIdle()
        assertEquals("no field, no search", 3, vm.state.value.cards.size)
        assertEquals("", vm.state.value.query)

        repeat(4) { w.instances.create("Extra $it", "1.20.1", Loader.VANILLA, null) }
        advanceUntilIdle()
        vm.setQuery("extra 2")
        advanceUntilIdle()
        assertEquals(listOf("Extra 2"), vm.state.value.cards.names())

        w.instances.delete(vm.state.value.cards.single().instance.id)
        advanceUntilIdle()
        assertFalse(vm.state.value.showSearch)
        assertEquals("", vm.state.value.query)
        assertEquals(6, vm.state.value.cards.size)
        w.instances.create("Extra 9", "1.20.1", Loader.VANILLA, null)
        advanceUntilIdle()
        assertEquals("the cleared search doesn't come back with the field", 7, vm.state.value.cards.size)
    }

    @Test
    fun filteringKeepsTheSelectedInstanceOpen() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        advanceUntilIdle()
        vm.setGroup(FakeData.FABRIC_ID, "Modded")
        vm.select(FakeData.FORGE_OLD_ID)
        advanceUntilIdle()

        vm.setGroupFilter(GroupFilter.Named("Modded"))
        advanceUntilIdle()
        assertEquals(listOf(FakeData.FABRIC_ID), vm.state.value.cards.map { it.instance.id })
        assertEquals(FakeData.FORGE_OLD_ID, vm.state.value.selectedId)
        assertEquals(FakeData.FORGE_OLD_ID, vm.state.value.selected?.instance?.id)

        w.instances.delete(FakeData.FORGE_OLD_ID)
        advanceUntilIdle()
        assertEquals("a deleted instance gives way to the first card", FakeData.FABRIC_ID, vm.state.value.selectedId)
    }

    @Test
    fun anEmptiedGroupDropsItsSavedFilter() = runTest(dispatcher) {
        val w = world()
        val saved = SavedStateHandle()
        val vm = home(w, saved)
        advanceUntilIdle()
        vm.setGroup(FakeData.FABRIC_ID, "Modded")
        advanceUntilIdle()
        vm.setGroupFilter(GroupFilter.Named("Modded"))
        advanceUntilIdle()
        assertEquals("Modded", saved.get<String>("group"))

        vm.setGroup(FakeData.FABRIC_ID, null)
        advanceUntilIdle()
        assertEquals(GroupFilter.All, vm.state.value.group)
        assertEquals(null, saved.get<String>("group"))
        vm.setGroup(FakeData.FABRIC_ID, "Modded")
        advanceUntilIdle()
        assertEquals("the group's return doesn't bring the filter back", GroupFilter.All, vm.state.value.group)
    }

    @Test
    fun aTypedGroupMatchesAnExistingOneIgnoringCase() = runTest(dispatcher) {
        val w = world()
        val vm = home(w)
        advanceUntilIdle()
        vm.setGroup(FakeData.FABRIC_ID, "Modded")
        advanceUntilIdle()
        vm.setGroup(FakeData.FORGE_PACK_ID, "  mODDED ")
        advanceUntilIdle()
        assertEquals("Modded", w.instances.get(FakeData.FORGE_PACK_ID)!!.settings.group)
        assertEquals(listOf("Modded"), vm.state.value.groups)

        assertEquals("x".repeat(GROUP_NAME_MAX), groupName("x".repeat(40), emptyList()))
        assertEquals(null, groupName("   ", listOf("Modded")))
        assertEquals("Survival", groupName("Survival", listOf("Modded")))
    }
}
