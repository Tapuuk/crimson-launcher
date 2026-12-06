package com.phonelauncher.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedTextTest {
    @Test
    fun lateEchoesOfOwnTypingDontRewindTheField() {
        val t = TypedText("")
        t.type("a")
        t.type("ab")
        t.type("abc")
        t.sync("a")
        assertEquals("abc", t.text)
        t.sync("abc")
        assertEquals("abc", t.text)
    }

    @Test
    fun aChangeFromTheOwnerReplacesTheText() {
        val t = TypedText("")
        t.type("ab")
        t.sync("ab")
        t.sync("")
        assertEquals("", t.text)
    }
}
