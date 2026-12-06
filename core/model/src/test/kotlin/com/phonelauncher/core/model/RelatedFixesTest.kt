package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedFixesTest {
    private val fixes = listOf(
        Fix.SafeMode,
        Fix.DisableMods(listOf("physics.jar")),
        Fix.UpdateMod("physics.jar", null),
        Fix.DisableMods(listOf("physics.jar", "other.jar")),
    )

    private fun diagnosis(related: Boolean) = Diagnosis(
        signatureId = "pc_only_native", titleCode = "t", title = "t", explanation = "e",
        suspect = Suspect("physics.jar", "Physics Mod", Confidence.LOW, "stack frame", related = related),
        fixes = fixes, allMatches = emptyList(), details = "",
    )

    @Test
    fun aRelatedSuspectsOwnFixesAreSetApart() {
        assertEquals(listOf(Fix.DisableMods(listOf("physics.jar")), Fix.UpdateMod("physics.jar", null)), diagnosis(related = true).relatedFixes())
    }

    @Test
    fun aSuspectTheGameStoppedOnHasNoRelatedFixes() {
        assertEquals(emptyList<Fix>(), diagnosis(related = false).relatedFixes())
    }

    @Test
    fun aRelatedResourcePackKeepsOnlyItsOwnFix() {
        val d = diagnosis(related = true).copy(
            suspect = Suspect("Re-covered.zip", "Re-covered.zip", Confidence.LOW, "pack", related = true, kind = CauseKind.RESOURCE_PACK, target = "Re-covered.zip"),
            fixes = listOf(Fix.DisableResourcePack("Other.zip"), Fix.DisableResourcePack("Re-covered.zip"), Fix.ShareSession),
        )
        assertEquals(listOf(Fix.DisableResourcePack("Re-covered.zip")), d.relatedFixes())
    }

    @Test
    fun phoneSafeModeSeesOnlyModCulpritsAndTheCauseFix() {
        val pack = Culprit("Re-covered.zip", null, null, "line", CauseKind.RESOURCE_PACK, "Re-covered.zip")
        val mod = Culprit("physics.jar", "Physics Mod", "physics", "line")
        val d = diagnosis(related = false).copy(
            culprits = listOf(pack, mod),
            fixes = listOf(Fix.ShareSession, Fix.DisableResourcePack("Re-covered.zip"), Fix.DisableMods(listOf("physics.jar"))),
        )
        assertEquals(listOf(mod), d.modCulprits())
        assertEquals(Fix.DisableResourcePack("Re-covered.zip"), d.causeFix())
        assertEquals(null, d.copy(culprits = listOf(mod)).causeFix())
    }

    @Test
    fun fixesActOnlyOnTheirOwnKind() {
        assertEquals(true, Fix.ResetConfigFile("config/a.json").actsOn(CauseKind.CONFIG_FILE, "config/a.json"))
        assertEquals(false, Fix.ResetConfigFile("config/a.json").actsOn(CauseKind.MOD, "config/a.json"))
        assertEquals(false, Fix.DisableMods(listOf("a.zip")).actsOn(CauseKind.RESOURCE_PACK, "a.zip"))
        assertEquals(true, Fix.DisableShaders.actsOn(CauseKind.SHADER_PACK, "Bliss.zip"))
        assertEquals(false, Fix.ShareSession.actsOn(CauseKind.LAUNCHER, "display"))
    }
}
