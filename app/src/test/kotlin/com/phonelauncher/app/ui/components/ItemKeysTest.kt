package com.phonelauncher.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ItemKeysTest {
    @Test
    fun groupsListTheirHeaderThenTheirRows() {
        val keys = itemKeys {
            group("own", null, rows = listOf(GroupRow("own") {}))
            group("map-WORLD", { "World" }, rows = listOf(GroupRow("WORLD-capture") {}, GroupRow("WORLD-96") {}))
            item(key = "end") {}
            items(2, key = { "n$it" }) {}
        }
        assertEquals(listOf("own-own", "map-WORLD-header", "map-WORLD-WORLD-capture", "map-WORLD-WORLD-96", "end", "n0", "n1"), keys)
    }
}
