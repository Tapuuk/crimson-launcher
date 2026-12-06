package com.phonelauncher.app.ui.settings.accounts

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepingOrderTest {
    @Test
    fun anUpdateMidDragKeepsTheDraggedOrderAndTakesTheNewData() {
        val shown = listOf("b" to 0, "a" to 0, "c" to 0)
        val fresh = listOf("a" to 1, "c" to 1, "d" to 1)
        assertEquals(listOf("a" to 1, "c" to 1, "d" to 1), keepingOrder(shown, fresh) { it.first })
        assertEquals(listOf("c" to 1, "a" to 1), keepingOrder(listOf("c" to 0, "a" to 0), listOf("a" to 1, "c" to 1)) { it.first })
    }
}
