package com.phonelauncher.app

import com.phonelauncher.app.domain.OffStep
import com.phonelauncher.app.domain.WontStart
import com.phonelauncher.app.fake.FakeModpackImporter
import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import org.junit.Assert.assertEquals
import org.junit.Test

class WontStartTest {
    private val plan = FakeModpackImporter.samplePlan("pack").copy(
        entries = listOf(ModpackEntry(ModMetadata(ModSource.LOCAL, name = "JourneyMap"), "mods/journeymap-1.12.2-5.7.1.jar", blocked = true)),
        notAvailable = listOf("architectury-1.30.54.jar"),
    )

    private fun report(vararg needs: String) =
        WontStart.report(needs.map { UnmetRequirement("gui.jar", it) }, { "Slight GUI" }, plan, emptySet())

    @Test
    fun aMissingModTheLauncherCouldNotDownloadIsSaidToBeABrowserDownload() {
        assertEquals(listOf(WontStart("Slight GUI", "journeymap", WontStart.Why.BROWSER_DOWNLOAD)), report("journeymap"))
    }

    @Test
    fun aMissingModTheModrinthLookupLeftOutIsSaidToBeNotOnModrinth() {
        assertEquals(listOf(WontStart("Slight GUI", "architectury", WontStart.Why.NOT_ON_MODRINTH)), report("architectury"))
    }

    @Test
    fun aMissingModThePackNeverListedHasNoReason() {
        assertEquals(listOf(WontStart("Slight GUI", "cloth-config", null)), report("cloth-config"))
    }

    @Test
    fun aStepOffSurvivesTheWorkOutputAndNamesWhatItNeeded() {
        val root = OffStep("Twilight Forest Cave Fix", "twilightforest", missing = true)
        val cascade = OffStep("Fix Addon", "Twilight Forest Cave Fix", missing = false)
        assertEquals(root, OffStep.decode(root.encode()))
        assertEquals(cascade, OffStep.decode(cascade.encode()))
    }

    @Test
    fun stepsFollowTheOrderTheModsWereTurnedOffWithTheNameOfWhatEachNeeded() {
        val off = listOf(
            PhoneSafeEntry("i", PhoneSafeKind.OFF, "twilightfixes", 1, "tf.jar", "Twilight Forest Cave Fix", cause = PhoneSafeCause.UNOBTAINABLE, needs = "twilightforest"),
            PhoneSafeEntry("i", PhoneSafeKind.OFF, "fixaddon", 2, "fa.jar", "Fix Addon", cause = PhoneSafeCause.NEEDS, needs = "twilightfixes"),
            PhoneSafeEntry("i", PhoneSafeKind.OFF, "fixaddon2", 3, "fa2.jar", "Fix Addon 2", cause = PhoneSafeCause.NEEDS, needs = "fixaddon"),
        )

        assertEquals(
            listOf(
                OffStep("Twilight Forest Cave Fix", "twilightforest", true),
                OffStep("Fix Addon", "Twilight Forest Cave Fix", false),
                OffStep("Fix Addon 2", "Fix Addon", false),
            ),
            OffStep.of(off),
        )
    }

    @Test
    fun theReportSurvivesTheWorkOutput() {
        val w = WontStart("Slight GUI", "architectury", WontStart.Why.NOT_ON_MODRINTH)
        assertEquals(w, WontStart.decode(w.encode()))
        assertEquals(WontStart("A", "b", null), WontStart.decode(WontStart("A", "b", null).encode()))
        val pipe = WontStart("Mod | Name; 100%", "dep|id", WontStart.Why.BROWSER_DOWNLOAD)
        assertEquals(pipe, WontStart.decode(pipe.encode()))
    }

    @Test
    fun shortModIdDoesNotFalseMatchSubstring() {
        assertEquals(listOf(WontStart("Slight GUI", "ai", null)), report("ai"))
    }
}
