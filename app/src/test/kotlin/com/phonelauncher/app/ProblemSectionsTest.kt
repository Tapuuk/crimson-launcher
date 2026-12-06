package com.phonelauncher.app

import com.phonelauncher.app.ui.content.ProblemSection
import com.phonelauncher.app.ui.content.byProblem
import com.phonelauncher.core.model.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemSectionsTest {
    private val mods = listOf(
        "a" to Level.WORKS, "b" to Level.RISKY, "c" to Level.BROKEN, "d" to null,
        "e" to Level.BROKEN, "f" to Level.RISKY, "g" to Level.UNKNOWN,
    )

    @Test fun `broken first then warnings then the rest, each keeping its order`() {
        val sections = mods.byProblem { it.second }
        assertEquals(listOf(ProblemSection.WONT_WORK, ProblemSection.WARNINGS, ProblemSection.OTHER), sections.map { it.first })
        assertEquals(listOf("c", "e"), sections[0].second.map { it.first })
        assertEquals(listOf("b", "f"), sections[1].second.map { it.first })
        assertEquals(listOf("a", "d", "g"), sections[2].second.map { it.first })
    }

    @Test fun `empty sections are left out`() {
        val sections = mods.filter { it.second == Level.RISKY }.byProblem { it.second }
        assertEquals(listOf(ProblemSection.WARNINGS), sections.map { it.first })
        assertTrue(emptyList<Pair<String, Level>>().byProblem { it.second }.isEmpty())
    }

    @Test fun `a changed verdict moves the mod to another section`() {
        val before = mods.byProblem { it.second }
        val after = mods.map { if (it.first == "a") it.first to Level.BROKEN else it }.byProblem { it.second }
        assertEquals(listOf("c", "e"), before[0].second.map { it.first })
        assertEquals(listOf("a", "c", "e"), after[0].second.map { it.first })
    }
}
