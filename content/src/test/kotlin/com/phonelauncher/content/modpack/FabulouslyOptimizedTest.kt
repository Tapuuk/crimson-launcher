package com.phonelauncher.content.modpack

import com.phonelauncher.compat.DefaultCompatChecker
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.fixture
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Fabulously Optimized 6.5.0 with recorded Modrinth responses, checked by the real compat checker and rules. */
class FabulouslyOptimizedTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }

    @After fun close() = h.close()

    private object NoHistory : CompatHistory {
        override suspend fun record(outcome: ModOutcome) {}
        override suspend fun outcomes(deviceKey: String, modKey: String) = emptyList<ModOutcome>()
    }

    private fun checker(): DefaultCompatChecker {
        val scanner = JarScanner(ScanClock { System.nanoTime() })
        val rules = CompatRules(RulesSource { File("../compat/src/main/assets/compat/rules.json").inputStream() })
        return DefaultCompatChecker(rules, NoHistory, JarModIndex(h.paths, scanner, h.io), scanner, h.io)
    }

    private fun routeRecorded(withJars: Boolean) {
        h.apis.routeFixture("api.modrinth.com/v2/version_files", "modpack/fo650/version_files.json")
            .routeFixture("api.modrinth.com/v2/projects", "modpack/fo650/projects.json")
        if (withJars) {
            h.apis.routeFixture("cdn.modrinth.com/data/mOgUt4GM/versions/v6Xx3fbU/modmenu-11.0.4.jar", "modpack/fo650/modmenu-11.0.4.jar")
                .routeFixture("cdn.modrinth.com/data/3IuO68q1/versions/DuV4z8Sp/puzzle-fabric-2.3.0%2B1.21.1.jar", "modpack/fo650/puzzle-fabric-2.3.0+1.21.1.jar")
        }
    }

    private fun inspect(): ModpackPlan = runBlocking {
        withTimeout(60_000) {
            val pack = File(tmp.root, "fo.mrpack").apply { writeBytes(fixture("modpack/fo650/Fabulously.Optimized-v6.5.0.mrpack")) }
            val importer = h.importer(FakeInstances(), FakeGameInstaller(FakeInstances()), compat = checker())
            val last = importer.inspect(pack, testDevice).toList().last()
            assertTrue("expected Ready, got $last", last is ModpackInspection.Ready)
            (last as ModpackInspection.Ready).plan
        }
    }

    @Test
    fun inspectsWithNoBrokenVerdicts() {
        routeRecorded(withJars = true)
        val plan = inspect()

        assertEquals(50, plan.entries.size)
        val broken = plan.entries.filter { it.verdict.level == Level.BROKEN }
        assertEquals(
            listOf("mods/controlify-3.0.0+lts+1.21.1-fabric.jar" to listOf("controller_mod_incompatible")),
            broken.map { it.path to it.verdict.reasons.map { r -> r.code } },
        )

        val modMenu = plan.entries.single { it.path == "mods/modmenu-11.0.4.jar" }
        val placeholder = modMenu.meta.dependencies.single { it.projectId == "eXts2L7r" }
        assertEquals(DependencyKind.REQUIRED, placeholder.kind)
        assertEquals("placeholder-api", placeholder.modId)
        assertEquals(Level.WORKS, modMenu.verdict.level)
        assertEquals(Level.WORKS, plan.entries.single { it.path.startsWith("mods/puzzle-fabric") }.verdict.level)

        assertEquals(emptyList<String>(), h.apis.seen("cdn.modrinth.com").map { it.path })
        assertTrue(File(h.paths.cacheDir, "scan").walk().none { it.isFile })
    }

    @Test
    fun aPackTrustsItsAuthorEvenWithoutTheJars() {
        routeRecorded(withJars = false)
        val plan = inspect()
        assertEquals(
            listOf("mods/controlify-3.0.0+lts+1.21.1-fabric.jar"),
            plan.entries.filter { it.verdict.level == Level.BROKEN }.map { it.path },
        )
    }
}
