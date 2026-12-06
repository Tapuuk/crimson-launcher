package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.content.http.SiteBusyException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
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

class BrowsePagingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun hit(id: String) =
        ModProject(ModSource.MODRINTH, id, id, id, "", null, 0, null, emptyList(), emptySet(), emptyList())

    /** [total] results named after the query; [shift] moves later pages back by that many, as when rankings change between calls. */
    private inner class Catalog(val total: Int, val shift: Int = 0) : ModRepository {
        override val source = ModSource.MODRINTH
        val offsets = mutableListOf<Int>()
        var hold: CompletableDeferred<Unit>? = null

        override suspend fun search(query: ModSearchQuery): ModSearchPage {
            offsets += query.offset
            if (query.offset > 0) hold?.await()
            val start = if (query.offset > 0) query.offset - shift else 0
            val hits = (start until minOf(start + query.limit, total)).map { hit("${query.text}-$it") }
            return ModSearchPage(hits, query.offset, total)
        }

        override suspend fun project(projectId: String) = hit(projectId)
        override suspend fun versions(projectId: String, instance: Instance) = emptyList<ModMetadata>()
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }

    @Test
    fun scrollingOnListsEveryResultOnce() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val catalog = Catalog(total = 45)
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(catalog)))
        advanceUntilIdle()
        repeat(3) {
            vm.loadMore()
            advanceUntilIdle()
        }
        val ids = vm.state.value.all.map { it.project.projectId }
        assertEquals((0 until 45).map { "-$it" }, ids)
        assertFalse(vm.state.value.canLoadMore)
        assertEquals(listOf(0, 20, 40), catalog.offsets)
    }

    @Test
    fun aResultThatMovesToTheNextPageIsNotListedTwice() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(Catalog(total = 30, shift = 2))))
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        val ids = vm.state.value.all.map { it.project.projectId }
        assertEquals(ids.distinct(), ids)
    }

    @Test
    fun aBusySiteSaysWhenToTryAgain() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val busy = object : ModRepository by Catalog(total = 1) {
            override suspend fun search(query: ModSearchQuery): ModSearchPage = throw SiteBusyException("https://api.modrinth.com/v2/search", 3)
        }
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(busy)))
        advanceUntilIdle()
        assertTrue(vm.state.value.error)
        assertEquals(3, vm.state.value.busyMinutes)
    }

    @Test
    fun aPageOfOnlyListedResultsGoesOnToTheNextOne() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val catalog = Catalog(total = 60, shift = 20)
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(catalog)))
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        assertEquals((0 until 40).map { "-$it" }, vm.state.value.all.map { it.project.projectId })
        assertEquals(listOf(0, 20, 40), catalog.offsets)
    }

    @Test
    fun aSlowEarlierSearchNeverReplacesTheResultsOfANewerOne() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val popular = CompletableDeferred<Unit>()
        val catalog = object : ModRepository by Catalog(total = 20) {
            override suspend fun search(query: ModSearchQuery): ModSearchPage {
                if (query.text.isEmpty()) popular.await()
                return ModSearchPage((0 until if (query.text.isEmpty()) 20 else 2).map { hit("${query.text}-$it") }, 0, 20)
            }
        }
        val vm = w.browse(null, ModSources(listOf(catalog)), type = com.phonelauncher.core.model.ProjectType.MODPACK)
        advanceUntilIdle()
        vm.setQuery("optimizationn")
        advanceUntilIdle()
        popular.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("optimizationn-0", "optimizationn-1"), vm.state.value.all.map { it.project.projectId })
    }

    @Test
    fun aPageForAnOldSearchIsDropped() = runTest(dispatcher) {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        val catalog = Catalog(total = 45).apply { hold = CompletableDeferred() }
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(catalog)))
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        vm.setQuery("sodium")
        advanceUntilIdle()
        catalog.hold!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.all.all { it.project.projectId.startsWith("sodium-") })
        assertEquals(20, vm.state.value.all.size)
    }
}
