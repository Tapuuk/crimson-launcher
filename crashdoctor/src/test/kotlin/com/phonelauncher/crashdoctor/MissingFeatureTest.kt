package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FixedModIndex
import com.phonelauncher.crashdoctor.testing.MemoryCompatHistory
import com.phonelauncher.crashdoctor.testing.MemoryInstances
import com.phonelauncher.crashdoctor.testing.SHIPPED_RENDERERS
import com.phonelauncher.crashdoctor.testing.SessionFolders
import com.phonelauncher.crashdoctor.testing.SimpleHeapPolicy
import com.phonelauncher.crashdoctor.testing.config
import com.phonelauncher.crashdoctor.testing.device
import com.phonelauncher.crashdoctor.testing.instance
import com.phonelauncher.diagnostics.SessionFiles
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MissingFeatureTest {
    @get:Rule val tmp = TemporaryFolder()

    private val jar = "whatareyouvotingfor2023-1.20.1-1.2.5.jar"
    private val mod = InstalledMod(jar, true, "abc", 10, ModMetadata(ModSource.MODRINTH, modId = "whatareyouvotingfor", name = "What Are You Voting For? 2023", version = "1.2.5"))
    private val needsLine = "\t\tIt requires openGLVersion 3.2 or above but 3.0 is available"

    private fun doctor() = DefaultCrashDoctor(
        source = { signaturesFile().inputStream() },
        instances = MemoryInstances(instance(loader = Loader.FORGE, mc = "1.20.1", java = 17)),
        modIndex = FixedModIndex(listOf(ModIndexEntry(jar, "whatareyouvotingfor", "What Are You Voting For? 2023", emptyList(), emptyList()))),
        compatHistory = MemoryCompatHistory(),
        heapPolicy = SimpleHeapPolicy(),
        autoSetup = ChainAutoSetup(listOf(RendererId.MOBILEGLUES)),
        nativeLibs = { emptyMap() },
        io = UnconfinedTestDispatcher(),
        renderers = SHIPPED_RENDERERS,
    )

    private fun session(renderer: String, requires: String = needsLine): File {
        val start = SessionStart(instance(loader = Loader.FORGE, mc = "1.20.1", java = 17), device(), config(RendererId(renderer)), listOf(mod), "test")
        val dir = SessionFolders.write(File(tmp.root, "s"), start, ExitInfo(1, null, ExitReason.JAVA_CRASH, 1_700_000_100_000L), emptyList())
        val text = File(fixturesRoot(), "mod_missing_feature/crash-report.txt").readText().replace(needsLine, requires)
        File(dir, "${SessionFiles.CRASH_REPORTS}/crash-1.txt").apply { parentFile.mkdirs() }.writeText(text)
        return dir
    }

    @Test
    fun aVersionAboveTheRendererIsTheModsToTurnOff() = runTest {
        val d = doctor().analyze(session("mobileglues", "\t\tIt requires openGLVersion 4.6 or above but 3.0 is available"))

        assertEquals("mod_missing_feature", d.signatureId)
        assertEquals(listOf(jar), d.culprits.map { it.fileName })
        assertEquals(Fix.DisableMods(listOf(jar)), d.fixes.first())
        assertEquals(mapOf("feature" to "openGLVersion", "needed" to "4.6", "available" to "3.0"), d.args.filterKeys { it != "mod" })
        assertTrue(d.duringLoading)
    }

    @Test
    fun aVersionTheRendererProvidesIsTheLaunchersGapAndBlamesNoMod() = runTest {
        val d = doctor().analyze(session("mobileglues"))

        assertEquals("launcher_gl_gap", d.signatureId)
        assertTrue(d.culprits.isEmpty())
        assertNull(d.suspect)
        assertEquals(Fix.ShareSession, d.fixes.first())
    }

    @Test
    fun theVersionOfARendererThatReportsLessThanTheModNeedsTurnsTheModOff() = runTest {
        val d = doctor().analyze(session("gl4es"))

        assertEquals("mod_missing_feature", d.signatureId)
        assertEquals(listOf(jar), d.culprits.map { it.fileName })
    }

    @Test
    fun aRendererTheCatalogDoesNotKnowCannotShowAGap() = runTest {
        val d = doctor().analyze(session("someday"))

        assertEquals("mod_missing_feature", d.signatureId)
        assertEquals(listOf(jar), d.culprits.map { it.fileName })
    }

    @Test
    fun aFeatureThatIsNotOpenGlIsNeverTheLaunchersGap() = runTest {
        val d = doctor().analyze(session("zink", "\t\tIt requires javaVersion 21 or above but 17 is available"))

        assertEquals("mod_missing_feature", d.signatureId)
        assertEquals(listOf(jar), d.culprits.map { it.fileName })
    }

    @Test
    fun glVersionsCompareByMajorThenMinor() {
        assertEquals(GlVersion(3, 2), GlVersion.parse("3.2"))
        assertEquals(GlVersion(4, 0), GlVersion.parse("4"))
        assertNull(GlVersion.parse("x.y"))
        assertNull(GlVersion.parse(null))
        assertTrue(GlVersion(4, 0) > GlVersion(3, 3))
        assertTrue(GlVersion(3, 3) > GlVersion(3, 2))
        assertTrue(GlVersion(3, 1) < GlVersion(3, 2))
    }
}
