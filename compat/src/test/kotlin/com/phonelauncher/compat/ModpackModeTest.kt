package com.phonelauncher.compat

import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.testing.ElfBytes
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModpackModeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bundled = RulesSource { File("src/main/assets/compat/rules.json").inputStream() }
    private fun checker() = Fixtures.checker(tmp.newFolder(), rules = bundled)

    private val tags = listOf("1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.21.5", "1.21.6", "1.21.7", "1.21.8", "1.21.9", "1.21.10", "26.1", "26.2")
    private val on263 = Fixtures.instance(Loader.FABRIC, "26.3")

    private fun meta(
        modId: String? = null,
        projectId: String? = "proj1",
        loaders: Set<Loader> = setOf(Loader.FABRIC),
        versions: List<String> = tags,
        deps: List<ModDependency> = emptyList(),
    ) = ModMetadata(ModSource.MODRINTH, projectId = projectId, modId = modId, name = "Mod", loaders = loaders, gameVersions = versions, dependencies = deps)

    private fun CompatVerdict.findings() = reasons.filter { it.level != Level.WORKS }

    @Test fun `toolbar sounds in a pack gets no finding`() = runTest {
        val v = checker().quick(meta(), Fixtures.ctx(on263, modpack = true))
        assertEquals(Level.WORKS, v.level)
        assertTrue(v.findings().toString(), v.findings().isEmpty())
    }

    @Test fun `the same mod added alone is a version warning`() = runTest {
        val v = checker().quick(meta(), Fixtures.ctx(on263))
        assertEquals(Level.RISKY, v.level)
        assertEquals("Not marked for 26.3 by its author. Made for 1.21 to 26.2.", v.findings().single().fallbackText)
    }

    @Test fun `a pack skips loader and dependency and conflict checks`() = runTest {
        val deps = listOf(
            ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", name = "Sodium"),
            ModDependency(DependencyKind.INCOMPATIBLE, projectId = "gvQqBUqZ", name = "Lithium"),
        )
        val installed = listOf(Fixtures.installed("lithium.jar", projectId = "gvQqBUqZ"))
        val m = meta(loaders = setOf(Loader.FORGE), deps = deps)
        val ctx = Fixtures.ctx(on263, installed = installed)
        assertEquals(Level.BROKEN, checker().quick(m, ctx).level)
        val v = checker().quick(m, ctx.copy(modpack = true))
        assertEquals(Level.WORKS, v.level)
        assertTrue(v.findings().isEmpty())
    }

    @Test fun `a pack jar whose own range excludes the version gets no finding`() = runTest {
        val jar = JarBuilder().fabric(minecraft = "~1.21").clazz("a/B")
        val alone = checker().deep(jar.writeTo(tmp.newFile()), Fixtures.ctx(on263))
        assertEquals(Level.BROKEN, alone.level)
        val v = checker().deep(jar.writeTo(tmp.newFile()), Fixtures.ctx(on263, modpack = true))
        assertEquals(Level.WORKS, v.level)
        assertTrue(v.findings().toString(), v.findings().isEmpty())
    }

    @Test fun `a pack jar with only x86 natives is flagged`() = runTest {
        val jar = JarBuilder().fabric().clazz("a/B").file("natives/libfoo.so", ElfBytes.of(ElfBytes.X86_64))
        val v = checker().deep(jar.writeTo(tmp.newFile()), Fixtures.ctx(on263, modpack = true))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("pc_only_native"), v.findings().map { it.code })
    }

    @Test fun `a pack jar that opens a Swing window is flagged`() = runTest {
        val jar = JarBuilder().fabric().clazz("a/B", classRefs = listOf("javax/swing/JFrame"))
        val v = checker().deep(jar.writeTo(tmp.newFile()), Fixtures.ctx(on263, modpack = true))
        assertEquals(listOf("desktop_ui"), v.findings().map { it.code })
    }

    @Test fun `iris in a pack is flagged with its rule reason`() = runTest {
        val v = checker().quick(meta(modId = "iris", projectId = "YL57xq9U"), Fixtures.ctx(on263, modpack = true))
        assertEquals(Level.RISKY, v.level)
        val r = v.findings().single()
        assertEquals("shaders_may_not_work", r.code)
        assertEquals(ReasonSource.RULES_DB, r.source)
        assertEquals("pojav-iris", r.args["rule"])
    }

    @Test fun `optifine oculus and canvas are flagged too`() = runTest {
        for (id in listOf("optifine", "oculus", "canvas")) {
            val v = checker().quick(meta(modId = id, projectId = null), Fixtures.ctx(on263, modpack = true))
            assertEquals(id, Level.RISKY, v.level)
        }
    }
}
