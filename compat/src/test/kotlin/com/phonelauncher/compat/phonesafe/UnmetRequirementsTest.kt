package com.phonelauncher.compat.phonesafe

import com.phonelauncher.compat.index.RangeNeed
import org.junit.Assert.assertEquals
import org.junit.Test

class UnmetRequirementsTest {
    private fun mod(file: String, id: String, vararg requires: String, enabled: Boolean = true, known: Boolean = true) =
        ModDeps(file, enabled, id, setOf(id), requires.toList(), known)

    @Test
    fun aRequiredModNoFileProvidesIsReported() {
        val mods = listOf(mod("gui.jar", "slight-gui-modifications", "architectury", "minecraft", "fabricloader", "java"))
        assertEquals(listOf(UnmetRequirement("gui.jar", "architectury")), UnmetRequirements.find(mods))
    }

    @Test
    fun aRequiredModAnotherEnabledFileProvidesIsFine() {
        val mods = listOf(mod("gui.jar", "gui", "architectury"), mod("arch.jar", "architectury"))
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(mods))
    }

    @Test
    fun aJarThatNamesNoModIdIsTheProviderWhenItsFileNameSaysSo() {
        val unnamed = ModDeps("GalacticraftCore-1.12.2-4.0.2.jar", true, null, emptySet(), emptyList(), false)
        val mods = listOf(mod("extra.jar", "extraplanets", "galacticraftcore", "journeymap"), unnamed)
        assertEquals(listOf(UnmetRequirement("extra.jar", "journeymap")), UnmetRequirements.find(mods))
    }

    @Test
    fun aJarThatNamesItsOwnIdIsNotTheProviderOfAModWhoseNameItHolds() {
        val mods = listOf(
            mod("certain_questing_additions.jar", "certain_questing_additions", "ftbquests"),
            mod("ftbquestsfreezefix-forge-1.0.0-1.20.1.jar", "ftbquestsfreezefix"),
        )
        assertEquals(listOf(UnmetRequirement("certain_questing_additions.jar", "ftbquests")), UnmetRequirements.find(mods))
    }

    @Test
    fun fabricApiAnswersAModThatAsksForFabric() {
        val bclib = mod("bclib.jar", "bclib", "fabric", "minecraft")
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(listOf(bclib, mod("fabric-api.jar", "fabric_api"))))
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(listOf(bclib, mod("forgified.jar", "fabric-api"))))
        assertEquals(listOf(UnmetRequirement("bclib.jar", "fabric")), UnmetRequirements.find(listOf(bclib)))
    }

    @Test
    fun aModsOwnFileNameNeverProvidesWhatItNeeds() {
        val stages = ModDeps("JourneyMapStages-1.12.2-2.0.9.jar", true, "jmapstages", setOf("jmapstages"), listOf("journeymap"))
        assertEquals(listOf(UnmetRequirement("JourneyMapStages-1.12.2-2.0.9.jar", "journeymap")), UnmetRequirements.find(listOf(stages)))
    }

    @Test
    fun anIdIsMatchedWithoutCase() {
        val mods = listOf(mod("a.jar", "a", "GalacticraftCore"), mod("core.jar", "galacticraftcore"))
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(mods))
    }

    @Test
    fun aTurnedOffProviderDoesNotCount() {
        val mods = listOf(mod("gui.jar", "gui", "architectury"), mod("arch.jar", "architectury", enabled = false))
        assertEquals(listOf(UnmetRequirement("gui.jar", "architectury")), UnmetRequirements.find(mods))
    }

    @Test
    fun aModThatDoesNotSayWhatItNeedsAndATurnedOffModAreNeverReported() {
        val mods = listOf(mod("old.jar", "old", "journeymap", known = false), mod("off.jar", "off", "x", enabled = false))
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(mods))
    }

    @Test
    fun aMissingModCarriesTheRangeTheModThatNeedsItDeclares() {
        val range = RangeNeed("FABRIC", listOf(">=1.5.112"))
        val mods = listOf(ModDeps("gui.jar", true, "gui", setOf("gui"), listOf("architectury"), true, mapOf("architectury" to listOf(range))))
        assertEquals(listOf(UnmetRequirement("gui.jar", "architectury", listOf(range))), UnmetRequirements.find(mods))
    }

    @Test
    fun qslSatisfiesModsThatAskForFabricOrFabricApi() {
        val needsFabric = mod("bclib.jar", "bclib", "fabric")
        val needsFabricApi = mod("iris.jar", "iris", "fabric-api")
        val needsUnderscore = mod("sodium.jar", "sodium", "fabric_api")
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(listOf(needsFabric, needsFabricApi, needsUnderscore, mod("qsl.jar", "quilted_fabric_api"))))
        assertEquals(emptyList<UnmetRequirement>(), UnmetRequirements.find(listOf(needsFabric, needsFabricApi, needsUnderscore, mod("qsl.jar", "qsl"))))
    }
}
