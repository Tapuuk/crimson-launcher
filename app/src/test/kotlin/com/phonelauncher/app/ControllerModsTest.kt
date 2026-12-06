package com.phonelauncher.app

import com.phonelauncher.app.ui.content.ContentItem
import com.phonelauncher.app.ui.content.ProblemSection
import com.phonelauncher.app.ui.content.byProblem
import com.phonelauncher.app.ui.instance.mods.ModsUiState
import com.phonelauncher.app.ui.modpack.ModpackUiState
import com.phonelauncher.core.model.CONTROLLER_MOD_CODE
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.isControllerMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerModsTest {
    private val controller = CompatVerdict(Level.BROKEN, listOf(CompatReason(CONTROLLER_MOD_CODE, Level.BROKEN, ReasonSource.RULES_DB, "c")), emptyList())
    private val wrongLoader = CompatVerdict(Level.BROKEN, listOf(CompatReason("wrong_loader", Level.BROKEN, ReasonSource.METADATA, "w")), emptyList())
    private val risky = CompatVerdict(Level.RISKY, listOf(CompatReason("x", Level.RISKY, ReasonSource.RULES_DB, "r")), emptyList())
    private val works = CompatVerdict(Level.WORKS, emptyList(), emptyList())

    private fun entry(name: String, v: CompatVerdict) =
        ModpackEntry(ModMetadata(source = ModSource.MODRINTH, name = name, fileName = "$name.jar"), "mods/$name.jar", v)

    private val plan = ModpackPlan(
        "Pack", "1", "1.21.1", Loader.FABRIC, null,
        listOf(entry("ok", works), entry("controlify", controller), entry("forge", wrongLoader), entry("iris", risky)),
        overrideFiles = 0,
    )

    @Test fun `a controller mod is told apart from other broken mods`() {
        assertTrue(controller.isControllerMod)
        assertFalse(wrongLoader.isControllerMod)
        assertFalse((null as CompatVerdict?).isControllerMod)
    }

    @Test fun `install leaves controller mods off with the broken switch on or off`() {
        val on = ModpackUiState(plan = plan, skipBroken = true)
        val off = ModpackUiState(plan = plan, skipBroken = false)
        assertEquals(setOf("mods/controlify.jar", "mods/forge.jar"), on.skipSet)
        assertEquals(setOf("mods/controlify.jar"), off.skipSet)
        assertEquals(1, on.broken)
        assertEquals(1, on.controllers)
        assertFalse(on.lockedOff(plan.entries[1]))
        assertTrue(on.lockedOff(plan.entries[2]))
    }

    @Test fun `a controller mod ticked back on during install stays on through switch changes`() {
        val kept = ModpackUiState(plan = plan, skipBroken = true).toggled("mods/controlify.jar")
        assertEquals(setOf("mods/forge.jar"), kept.skipSet)
        assertEquals(emptySet<String>(), kept.copy(skipBroken = false).skipSet)
        assertEquals(setOf("mods/controlify.jar", "mods/forge.jar"), kept.toggled("mods/controlify.jar").skipSet)
        assertEquals(setOf("mods/ok.jar", "mods/controlify.jar", "mods/forge.jar"), ModpackUiState(plan = plan).toggled("mods/ok.jar").skipSet)
    }

    @Test fun `install review lists controller mods last of the problems, above the rest`() {
        val sections = plan.entries.byProblem({ it.verdict.isControllerMod }) { it.verdict.level }
        assertEquals(listOf(ProblemSection.WONT_WORK, ProblemSection.WARNINGS, ProblemSection.CONTROLLER, ProblemSection.OTHER), sections.map { it.first })
        assertEquals(listOf("mods/controlify.jar"), sections[2].second.map { it.path })
    }

    @Test fun `instance mod list puts controller mods last of the problems, on or off`() {
        val mods = listOf(
            InstalledMod("ok.jar", true, "ok.jar", 1, verdict = works),
            InstalledMod("pad.jar", true, "pad.jar", 1, verdict = controller),
            InstalledMod("forge.jar", true, "forge.jar", 1, verdict = wrongLoader),
            InstalledMod("stick.jar", false, "stick.jar", 1, verdict = controller),
            InstalledMod("iris.jar", true, "iris.jar", 1, verdict = risky),
        )
        val state = ModsUiState(mods = mods)
        val items = mods.map(state::item)
        assertTrue(items.single { it.key == "pad.jar" }.controller)
        assertTrue(items.single { it.key == "pad.jar" }.enabled)
        val sections = items.byProblem({ it.controller }) { it.warning }
        assertEquals(listOf(ProblemSection.WONT_WORK, ProblemSection.WARNINGS, ProblemSection.CONTROLLER, ProblemSection.OTHER), sections.map { it.first })
        assertEquals(listOf("pad.jar", "stick.jar"), sections[2].second.map(ContentItem::key))
        assertEquals(listOf("ok.jar"), sections[3].second.map(ContentItem::key))
    }
}
