package com.phonelauncher.compat

import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.index.JavaChoice
import com.phonelauncher.compat.index.JavaNeed
import com.phonelauncher.compat.index.JavaPick
import com.phonelauncher.compat.index.ModJava
import com.phonelauncher.compat.index.RangeNeed
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.compat.phonesafe.UnmetRequirements
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.compat.testing.TempPaths
import com.phonelauncher.core.model.InstalledMod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModJavaTest {
    @get:Rule val tmp = TemporaryFolder()

    private val runtimes = listOf(8, 17, 21, 25)
    private fun need(vararg v: String, syntax: String = "FABRIC") = listOf(JavaNeed(syntax, v.toList()))

    @Test
    fun noModAsksForJavaSoTheGamesOwnRuntimeStays() {
        assertEquals(JavaChoice(8), JavaPick.choose(emptyMap(), 8, runtimes))
    }

    @Test
    fun aModThatNeedsJava16GetsTheLowestRuntimeAbove() {
        assertEquals(JavaChoice(17, listOf("caffeine.jar")), JavaPick.choose(mapOf("caffeine.jar" to need(">=16")), 8, runtimes))
    }

    @Test
    fun theHighestRequirementOfAllModsDecides() {
        val needs = mapOf("a.jar" to need(">=16"), "b.jar" to need(">=21"), "c.jar" to need(">=8"))
        assertEquals(JavaChoice(21, listOf("a.jar", "b.jar")), JavaPick.choose(needs, 8, runtimes))
    }

    @Test
    fun theGamesMinimumIsNeverGoneBelow() {
        assertEquals(JavaChoice(21), JavaPick.choose(mapOf("a.jar" to need(">=8")), 21, runtimes))
    }

    @Test
    fun aRequirementNothingMeetsFallsBackToTheHighestRuntime() {
        assertEquals(25, JavaPick.choose(mapOf("a.jar" to need(">=99")), 8, runtimes).major)
    }

    @Test
    fun anUnreadableRequirementIsIgnored() {
        assertEquals(JavaChoice(8), JavaPick.choose(mapOf("a.jar" to need(">=16", syntax = "UNKNOWN")), 8, runtimes))
    }

    @Test
    fun aNestedModsJavaRequirementIsReadFromTheJarThatCarriesIt() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder()
            .text("fabric.mod.json", """{"id":"sodium-extra","version":"0.4.0","depends":{"minecraft":"1.16.x","java":">=8"}}""")
            .nested(
                "META-INF/jars/caffeineconfig.jar",
                JarBuilder().text("fabric.mod.json", """{"id":"caffeineconfig","version":"1.0.0","depends":{"java":">=16"}}"""),
            )
            .writeTo(File(mods, "sodium-extra.jar"))
        JarBuilder().text("fabric.mod.json", """{"id":"plain","version":"1","depends":{"java":">=8"}}""").writeTo(File(mods, "plain.jar"))
        val installed = listOf("sodium-extra.jar", "plain.jar").map { InstalledMod(it, true, "", 0, null) }
        val modJava = ModJava(JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined), paths)

        val choice = modJava.choose(Fixtures.instance(minecraft = "1.16.5"), installed, 8, runtimes)

        assertEquals(JavaChoice(17, listOf("sodium-extra.jar")), choice)
    }

    @Test
    fun aTurnedOffModIsNotAsked() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder().text("fabric.mod.json", """{"id":"needy","version":"1","depends":{"java":">=21"}}""").writeTo(File(mods, "needy.jar.disabled"))
        val installed = listOf(InstalledMod("needy.jar", false, "", 0, null))
        val modJava = ModJava(JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined), paths)
        assertEquals(JavaChoice(8), modJava.choose(Fixtures.instance(), installed, 8, runtimes))
    }

    @Test
    fun aJarsDeclaredRangeForAMissingModIsKeptAndAWildcardIsNot() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder()
            .text("fabric.mod.json", """{"id":"slight-gui","version":"1.7.1","depends":{"architectury":">=1.5.112","cloth-config":"*","minecraft":"1.16.x"}}""")
            .writeTo(File(mods, "slight-gui.jar"))
        val installed = listOf(InstalledMod("slight-gui.jar", true, "", 0, null))
        val reader = ModDepsReader(JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined), paths)

        val unmet = UnmetRequirements.find(reader.read(Fixtures.instance(minecraft = "1.16.5"), installed))

        assertEquals(
            listOf(
                UnmetRequirement("slight-gui.jar", "architectury", listOf(RangeNeed("FABRIC", listOf(">=1.5.112")))),
                UnmetRequirement("slight-gui.jar", "cloth-config", emptyList()),
            ),
            unmet.sortedBy { it.needs } .filter { it.needs != "minecraft" },
        )
    }
}
