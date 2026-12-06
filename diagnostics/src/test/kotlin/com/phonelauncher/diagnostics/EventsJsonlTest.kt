package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventsJsonlTest {
    private val all = listOf(
        SessionEvent.RendererInit(1, 10, RendererId.ZINK, "4.6"),
        SessionEvent.FirstFrame(2, 20),
        SessionEvent.TrimMemory(3, 30, 15),
        SessionEvent.LowMemory(4, 40, 123_456_789),
        SessionEvent.ThermalStatus(5, 50, 3),
        SessionEvent.AppBackground(6, 60),
        SessionEvent.AppForeground(7, 70),
        SessionEvent.FixApplied(8, 80, "fix-1", Fix.SwitchRenderer(RendererId.GL4ES)),
        SessionEvent.Note(9, 90, "engine", "line, with \"quotes\"\nand a newline"),
    )

    @Test
    fun roundTripEveryKind() {
        val text = all.joinToString("") { DiagnosticsJson.encodeEvent(it) + "\n" }
        assertEquals(all.size, text.lines().count { it.isNotEmpty() })
        assertEquals(all, DiagnosticsJson.decodeEvents(text))
    }

    @Test
    fun oneObjectPerLineWithTypeField() {
        val line = DiagnosticsJson.encodeEvent(SessionEvent.ThermalStatus(5, 50, 3))
        assertFalse(line.contains('\n'))
        assertTrue(line, line.contains("\"type\":\"thermal_status\""))
    }

    @Test
    fun cutOffLastLineIsSkipped() {
        val text = DiagnosticsJson.encodeEvent(all[0]) + "\n" + "{\"type\":\"first_fr"
        assertEquals(listOf(all[0]), DiagnosticsJson.decodeEvents(text))
    }
}
