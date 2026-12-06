package com.phonelauncher.app

import com.phonelauncher.app.ui.modpack.ModpackUiState
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.RendererId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModpackSuggestionTest {
    private fun plan(vararg fixes: String) = ModpackPlan(
        "Pack", "1", "1.21.4", Loader.FABRIC, "0.18.4",
        fixes.map(::RendererId).mapIndexed { i, to ->
            val name = "mods/m$i.jar"
            ModpackEntry(
                ModMetadata(source = ModSource.MODRINTH, name = name, fileName = "m$i.jar", sha1 = "$i".padStart(40, '0')),
                name,
                CompatVerdict(Level.RISKY, emptyList(), listOf(Fix.SwitchRenderer(to))),
            )
        },
        overrideFiles = 0,
    )

    @Test
    fun suggestsTheModeMostRiskyModsAskFor() {
        assertEquals(RendererId.ZINK, ModpackUiState(plan = plan("zink", "zink", "gl4es")).suggestedMode)
    }

    @Test
    fun neverSuggestsAModeThePhoneCannotRun() {
        val state = ModpackUiState(plan = plan("zink", "zink", "gl4es"), unusableModes = setOf(RendererId.ZINK))
        assertEquals(RendererId.GL4ES, state.suggestedMode)
        assertNull(ModpackUiState(plan = plan("zink"), unusableModes = setOf(RendererId.ZINK)).suggestedMode)
    }
}
