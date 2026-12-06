package com.phonelauncher.app.ui.logs

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogViewStateTest {
    @Test
    fun scrollPositionSurvivesSaveAndRestore() {
        val view = LogViewState(searching = false, query = "x", wrap = false, follow = false, index = 120, offset = 7)
        val saved = with(LogViewStateSaver) { SaverScope { true }.save(view) }!!
        val back = LogViewStateSaver.restore(saved)!!
        assertEquals(120, back.list.firstVisibleItemIndex)
        assertEquals(7, back.list.firstVisibleItemScrollOffset)
        assertFalse(back.follow)
        assertEquals("x", back.query)
    }
}
