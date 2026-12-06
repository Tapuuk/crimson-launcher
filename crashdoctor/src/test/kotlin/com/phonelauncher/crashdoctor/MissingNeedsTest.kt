package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.ModNeed
import org.junit.Assert.assertEquals
import org.junit.Test

class MissingNeedsTest {
    private val mods = listOf(
        KnownMod("twilightfixes-1.0.jar", "twilightfixes", "Twilight Forest Cave Fix", emptyList(), emptyList()),
        KnownMod("alexscaves-2.0.2.jar", "alexscaves", "Alex's Caves", emptyList(), emptyList()),
        KnownMod("noid.jar", null, null, emptyList(), emptyList()),
    )

    private fun forge(missing: String, by: String) =
        "Mod ID: '$missing', Requested by: '$by', Expected range: '[4.3.2145,)', Actual version: '[MISSING]'"

    @Test
    fun forgeLinePairsTheRequesterWithTheMissingMod() {
        val needs = MissingNeeds.of(listOf(forge("twilightforest", "twilightfixes")), mods)

        assertEquals(listOf("twilight forest cave fix" to "twilightforest"), needs.map { it.name!!.lowercase() to it.missing })
        assertEquals("twilightfixes-1.0.jar", needs.single().fileName)
    }

    @Test
    fun severalRequestersAreEachPaired() {
        val needs = MissingNeeds.of(listOf(forge("twilightforest", "twilightfixes"), forge("citadel", "alexscaves")), mods)

        assertEquals(
            listOf("twilightfixes-1.0.jar" to "twilightforest", "alexscaves-2.0.2.jar" to "citadel"),
            needs.map { it.fileName to it.missing },
        )
    }

    @Test
    fun theSamePairTwiceIsOneNeed() {
        val line = forge("citadel", "alexscaves")
        assertEquals(1, MissingNeeds.of(listOf(line, line), mods).size)
    }

    @Test
    fun aRequesterThatIsNotInstalledIsLeftOut() {
        assertEquals(emptyList<ModNeed>(), MissingNeeds.of(listOf(forge("citadel", "ghostmod")), mods))
    }

    @Test
    fun legacyForgeLineNamesTheMissingModBeforeItsVersion() {
        val line = "net.minecraftforge.fml.common.MissingModsException: Mod alexscaves (Alex) requires [citadel@[1.12.2-5.5.4,1.12.2-5.5.4]]"

        assertEquals(listOf("citadel"), MissingNeeds.of(listOf(line), mods).map { it.missing })
    }

    @Test
    fun neoForgeLineNamesTheMissingMod() {
        val line = "Error during pre-loading phase: Mod alexscaves requires teutonlib 1.2.0 or above, and below 1.3.0"

        assertEquals(listOf("teutonlib"), MissingNeeds.of(listOf(line), mods).map { it.missing })
    }

    @Test
    fun aLongLineIsCut() {
        val needs = MissingNeeds.of(listOf(forge("a".repeat(400), "alexscaves").replace("Expected range: '[4.3.2145,)'", "Expected range: '" + "x".repeat(400) + "'")), mods)

        assertEquals(true, needs.all { it.line.length <= 300 })
    }
}
