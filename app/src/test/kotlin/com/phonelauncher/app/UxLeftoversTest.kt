package com.phonelauncher.app

import com.phonelauncher.app.ui.create.matching
import com.phonelauncher.app.ui.home.HomeSection
import com.phonelauncher.app.ui.home.HomeUiState
import com.phonelauncher.app.ui.home.InstanceCard
import com.phonelauncher.app.ui.home.without
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UxLeftoversTest {
    private val versions = listOf("1.21.1", "1.20.1", "1.12.2", "1.8.9", "1.8", "b1.7.3").map { it to it }

    @Test fun versionSearchKeepsEntriesContainingTheTextAnyCase() {
        assertEquals(listOf("1.8.9", "1.8"), versions.matching("1.8").map { it.second })
        assertEquals(listOf("b1.7.3"), versions.matching(" B1 ").map { it.second })
        assertEquals(emptyList<String>(), versions.matching("9.9").map { it.second })
    }

    @Test fun versionSearchListsEntriesStartingWithTheTextFirst() {
        val list = listOf("1.21.8", "1.8.9", "1.8", "1.9").map { it to it }
        assertEquals(listOf("1.8.9", "1.8", "1.21.8"), list.matching("1.8").map { it.second })
    }

    @Test fun blankVersionSearchKeepsEverything() {
        assertEquals(versions, versions.matching(""))
        assertEquals(versions, versions.matching("  "))
    }

    private fun card(id: String, group: String? = null) =
        InstanceCard(Instance(id, id, "1.21.1", Loader.VANILLA, createdAtEpochMs = 1, playTimeMs = 5, settings = com.phonelauncher.core.model.InstanceSettings(group = group)))

    @Test fun playBarMovesOffAnInstanceWhoseDeleteIsPending() {
        val a = card("a")
        val b = card("b")
        val state = HomeUiState(loading = false, cards = listOf(a, b), total = 2, selectedId = "a", selected = a, selectedPlayedMs = 5)
        val shown = state.without(setOf("a"))
        assertEquals(listOf("b"), shown.cards.map { it.instance.id })
        assertEquals("b", shown.selectedId)
        assertEquals(b, shown.selected)
    }

    @Test fun playBarEmptiesWhenTheLastInstanceIsPendingDelete() {
        val a = card("a")
        val shown = HomeUiState(loading = false, cards = listOf(a), total = 1, selectedId = "a", selected = a).without(setOf("a"))
        assertNull(shown.selectedId)
        assertNull(shown.selected)
        assertEquals(0, shown.total)
    }

    @Test fun pendingDeleteLeavesGroupSectionsToo() {
        val a = card("a", "g")
        val b = card("b", "g")
        val c = card("c")
        val state = HomeUiState(
            loading = false, cards = listOf(a, b, c), total = 3, selectedId = "c", selected = c,
            sections = listOf(HomeSection("g", listOf(a, b), false), HomeSection("", listOf(c), false)),
        )
        val shown = state.without(setOf("a", "b"))
        assertEquals(listOf(""), shown.sections.map { it.key })
        assertEquals("c", shown.selectedId)
    }

    @Test fun nothingPendingChangesNothing() {
        val a = card("a")
        val state = HomeUiState(loading = false, cards = listOf(a), total = 1, selectedId = "a", selected = a)
        assertEquals(state, state.without(emptySet()))
    }
}
