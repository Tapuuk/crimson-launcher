package com.phonelauncher.compat

import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.testing.FakeHistory
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuickCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixtureRules = RulesSource {
        """
        {"schemaVersion":2,"rules":[
          {"id":"sodium-gl4es","match":{"modrinthId":"AANobbMI","modId":"sodium","versionRange":{"min":"0.5.0"}},"appliesTo":{"renderers":["gl4es"]},
           "verdict":"RISKY","reason":{"code":"sodium_terrain_gl4es","fallbackText":"t"},"fix":{"type":"switch_renderer","to":null},"source":"https://example.com"},
          {"id":"sodium-vulkanmod","match":{"modrinthId":"AANobbMI","modId":"sodium"},"appliesTo":{"withMods":["vulkanmod","JYQhtZtO"]},
           "verdict":"BROKEN","reason":{"code":"crashes_with_vulkanmod","fallbackText":"t"},"source":"https://example.com"}
        ]}
        """.trimIndent().byteInputStream()
    }

    private fun meta(
        loaders: Set<Loader> = setOf(Loader.FABRIC),
        versions: List<String> = listOf("1.21", "1.21.1"),
        deps: List<ModDependency> = emptyList(),
        projectId: String = "proj1",
        modId: String? = null,
    ) = ModMetadata(ModSource.MODRINTH, projectId = projectId, modId = modId, name = "Mod", version = "1.0", loaders = loaders, gameVersions = versions, dependencies = deps)

    private fun outcome(result: ModResult, modKey: String, renderer: RendererId = RendererId.MOBILEGLUES, at: Long = 1) = ModOutcome(
        deviceKey = Fixtures.device.deviceKey, modKey = modKey, modVersion = "1.0", minecraftVersion = "1.21.1",
        loader = Loader.FABRIC, renderer = renderer, graphicsApi = GraphicsApi.OPENGL, result = result, atEpochMs = at,
    )

    private fun checker(history: FakeHistory = FakeHistory()) = Fixtures.checker(tmp.newFolder(), history, fixtureRules)

    @Test fun `matching metadata works`() = runTest {
        val v = checker().quick(meta(), Fixtures.ctx())
        assertEquals(Level.WORKS, v.level)
        assertEquals(emptyList<Any>(), v.reasons)
    }

    @Test fun `nothing known is unknown`() = runTest {
        assertEquals(Level.UNKNOWN, checker().quick(meta(loaders = emptySet(), versions = emptyList()), Fixtures.ctx()).level)
    }

    @Test fun `wrong loader is broken`() = runTest {
        val v = checker().quick(meta(loaders = setOf(Loader.FORGE)), Fixtures.ctx())
        assertEquals(Level.BROKEN, v.level)
        assertEquals("wrong_loader", v.reasons.single().code)
    }

    @Test fun `a fabric mod in a forge 1_20_1 game with sinytra connector is not broken`() = runTest {
        val forge = Fixtures.instance(Loader.FORGE, "1.20.1")
        val fabricMod = meta(versions = listOf("1.20.1"))
        val withConnector = Fixtures.ctx(forge, installed = listOf(Fixtures.installed("connector.jar", projectId = "u58R1TMW")))
        val v = checker().quick(fabricMod, withConnector)
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("through_connector"), v.reasons.map { it.code })
        val byModId = Fixtures.ctx(forge, installed = listOf(Fixtures.installed("c.jar", modId = "connectormod")))
        assertEquals(Level.RISKY, checker().quick(fabricMod, byModId).level)
    }

    @Test fun `a fabric mod stays broken in forge without connector or outside 1_20_1`() = runTest {
        val connector = Fixtures.installed("connector.jar", projectId = "u58R1TMW")
        val fabricMod = meta(versions = listOf("1.20.1", "1.21.1"))
        val noConnector = checker().quick(fabricMod, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.20.1")))
        assertEquals(listOf("wrong_loader"), noConnector.reasons.map { it.code })
        val otherVersion = checker().quick(fabricMod, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.21.1"), installed = listOf(connector)))
        assertEquals(listOf("wrong_loader"), otherVersion.reasons.map { it.code })
        val forgeMod = checker().quick(meta(loaders = setOf(Loader.NEOFORGE), versions = listOf("1.20.1")), Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.20.1"), installed = listOf(connector)))
        assertEquals(listOf("wrong_loader"), forgeMod.reasons.map { it.code })
    }

    @Test fun `quilt runs fabric mods`() = runTest {
        assertEquals(Level.WORKS, checker().quick(meta(), Fixtures.ctx(Fixtures.instance(Loader.QUILT))).level)
    }

    @Test fun `neoforge 1_20_1 runs forge mods but later neoforge does not`() = runTest {
        val m = meta(loaders = setOf(Loader.FORGE), versions = listOf("1.20.1", "1.21.1"))
        assertEquals(Level.WORKS, checker().quick(m, Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE, "1.20.1"))).level)
        assertEquals(Level.BROKEN, checker().quick(m, Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE, "1.21.1"))).level)
    }

    @Test fun `store tag mismatch on a near version is only risky`() = runTest {
        val v = checker().quick(meta(versions = listOf("1.20.1")), Fixtures.ctx())
        assertEquals("minecraft_version_not_tagged", v.reasons.single().code)
        assertEquals(Level.RISKY, v.level)
    }

    @Test fun `toolbar sounds tagged 1_21 to 26_2 is risky on 26_3 with a short range`() = runTest {
        val tags = listOf("1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.21.5", "1.21.6", "1.21.7", "1.21.8", "1.21.9", "1.21.10", "26.1", "26.2")
        val ctx = Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3"))
        val v = checker().quick(meta(versions = tags), ctx)
        assertEquals(Level.RISKY, v.level)
        assertEquals("Not marked for 26.3 by its author. Made for 1.21 to 26.2.", v.reasons.single().fallbackText)
    }

    @Test fun `missing required dependency is broken with install fix`() = runTest {
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", name = "Sodium")
        val v = checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(installed = listOf(Fixtures.installed("lithium.jar", projectId = "gvQqBUqZ"))))
        assertEquals(Level.BROKEN, v.level)
        assertEquals("missing_dependency", v.reasons.single().code)
        assertEquals(listOf<Fix>(Fix.InstallMod("AANobbMI", "Sodium", ModSource.MODRINTH)), v.fixes)
    }

    @Test fun `quilted fabric api stands in for fabric api`() = runTest {
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "P7dR8mSH", modId = "fabric-api", name = "Fabric API")
        val qfapi = Fixtures.installed("qfapi.jar", modId = "quilted_fabric_api", projectId = "qvIfYCYJ")
        val v = checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(Fixtures.instance(Loader.QUILT), installed = listOf(qfapi)))
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `a missing dependency with no name is called a required mod and one the store no longer has offers no install`() = runTest {
        val unnamed = ModDependency(DependencyKind.REQUIRED, projectId = "P7dR8mSH")
        val v = checker().quick(meta(deps = listOf(unnamed)), Fixtures.ctx())
        assertEquals("a required mod (P7dR8mSH)", v.reasons.single().args["mod"])
        assertEquals(listOf<Fix>(Fix.InstallMod("P7dR8mSH", "P7dR8mSH", ModSource.MODRINTH)), v.fixes)

        val gone = ModDependency(DependencyKind.REQUIRED, projectId = "DeLeTeD1", gone = true)
        val w = checker().quick(meta(deps = listOf(gone)), Fixtures.ctx())
        assertEquals(Level.BROKEN, w.level)
        assertEquals("a required mod (DeLeTeD1)", w.reasons.single().args["mod"])
        assertEquals(emptyList<Fix>(), w.fixes)
    }

    @Test fun `installed dependency is fine and disabled one is not`() = runTest {
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", name = "Sodium")
        val on = Fixtures.installed("sodium.jar", projectId = "AANobbMI")
        assertEquals(Level.WORKS, checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(installed = listOf(on))).level)
        val off = on.copy(enabled = false)
        assertEquals(Level.BROKEN, checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(installed = listOf(off))).level)
    }

    @Test fun `missing dependency with an unidentified local mod is risky`() = runTest {
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", name = "Sodium")
        val v = checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(installed = listOf(Fixtures.installed("random.jar"))))
        assertEquals(Level.RISKY, v.level)
        assertEquals("dependency_maybe_missing", v.reasons.single().code)
    }

    @Test fun `incompatible installed mod is broken with disable fix`() = runTest {
        val dep = ModDependency(DependencyKind.INCOMPATIBLE, projectId = "opti", name = "OptiFabric")
        val v = checker().quick(meta(deps = listOf(dep)), Fixtures.ctx(installed = listOf(Fixtures.installed("of.jar", projectId = "opti"))))
        assertEquals("conflicting_mod", v.reasons.single().code)
        assertEquals(listOf<Fix>(Fix.DisableMods(listOf("of.jar"))), v.fixes)
    }

    @Test fun `rule applies only on its renderer`() = runTest {
        val sodium = meta(projectId = "AANobbMI")
        val onGl4es = checker().quick(sodium, Fixtures.ctx(renderer = RendererId.GL4ES))
        assertEquals(Level.RISKY, onGl4es.level)
        assertEquals("sodium_terrain_gl4es", onGl4es.reasons.single().code)
        assertEquals(listOf<Fix>(Fix.SwitchRenderer(null)), onGl4es.fixes)
        assertEquals(Level.WORKS, checker().quick(sodium, Fixtures.ctx(renderer = RendererId.MOBILEGLUES)).level)
    }

    @Test fun `rule with withMods needs that mod installed`() = runTest {
        val sodium = meta(projectId = "AANobbMI")
        val ctx = Fixtures.ctx(installed = listOf(Fixtures.installed("vk.jar", projectId = "JYQhtZtO")))
        val v = checker().quick(sodium, ctx)
        assertEquals(Level.BROKEN, v.level)
        assertEquals("crashes_with_vulkanmod", v.reasons.single().code)
    }

    @Test fun `local worked beats a static rule`() = runTest {
        val sodium = meta(projectId = "AANobbMI")
        val history = FakeHistory(outcome(ModResult.WORKED, "AANobbMI", RendererId.GL4ES))
        val v = checker(history).quick(sodium, Fixtures.ctx(renderer = RendererId.GL4ES))
        assertEquals(Level.WORKS, v.level)
        assertEquals(listOf("worked_on_this_phone", "sodium_terrain_gl4es"), v.reasons.map { it.code })
        assertEquals(emptyList<Fix>(), v.fixes)
    }

    @Test fun `local crash beats a metadata match`() = runTest {
        val history = FakeHistory(outcome(ModResult.CRASHED, "proj1"))
        val v = checker(history).quick(meta(), Fixtures.ctx())
        assertEquals(Level.BROKEN, v.level)
        assertEquals("crashed_on_this_phone", v.reasons.single().code)
        assertEquals(listOf<Fix>(Fix.SwitchRenderer(null)), v.fixes)
    }

    @Test fun `newest local result wins`() = runTest {
        val history = FakeHistory(outcome(ModResult.CRASHED, "proj1", at = 1), outcome(ModResult.WORKED, "proj1", at = 2))
        assertEquals(Level.WORKS, checker(history).quick(meta(), Fixtures.ctx()).level)
    }

    @Test fun `history for another renderer is ignored`() = runTest {
        val history = FakeHistory(outcome(ModResult.CRASHED, "proj1", RendererId.GL4ES))
        assertEquals(Level.WORKS, checker(history).quick(meta(), Fixtures.ctx(renderer = RendererId.MOBILEGLUES)).level)
    }

    @Test fun `local history does not hide a wrong loader`() = runTest {
        val history = FakeHistory(outcome(ModResult.WORKED, "proj1"))
        assertEquals(Level.BROKEN, checker(history).quick(meta(loaders = setOf(Loader.FORGE)), Fixtures.ctx()).level)
    }

    @Test fun `deep scan uses local history by mod id`() = runTest {
        val jar = JarBuilder().fabric(id = "sodium").clazz("me/S").writeTo(tmp.newFile("s.jar"))
        val history = FakeHistory(outcome(ModResult.CRASHED, "sodium"))
        assertEquals(Level.BROKEN, Fixtures.checker(tmp.newFolder(), history, fixtureRules).deep(jar, Fixtures.ctx()).level)
    }

    @Test fun `deep scan applies rules by mod id`() = runTest {
        val jar = JarBuilder().text("fabric.mod.json", """{"id":"sodium","version":"0.6.0+mc1.21.1","depends":{"minecraft":">=1.21 <1.22"}}""")
            .clazz("me/S").writeTo(tmp.newFile("s.jar"))
        val v = Fixtures.checker(tmp.newFolder(), FakeHistory(), fixtureRules).deep(jar, Fixtures.ctx(renderer = RendererId.GL4ES))
        assertEquals(Level.RISKY, v.level)
        assertEquals("sodium_terrain_gl4es", v.reasons.first { it.level != Level.WORKS }.code)
    }

    @Test fun `embedded dependency is never missing`() = runTest {
        val dep = ModDependency(DependencyKind.EMBEDDED, projectId = "eXts2L7r", name = "Placeholder API")
        assertEquals(Level.WORKS, checker().quick(meta(deps = listOf(dep)), Fixtures.ctx()).level)
    }

    @Test fun `resource packs and shaders skip the loader and game version checks`() = runTest {
        for (type in listOf(ProjectType.RESOURCEPACK, ProjectType.SHADER)) {
            val m = meta(loaders = setOf(Loader.FORGE), versions = listOf("26.1")).copy(projectType = type)
            val v = checker().quick(m, Fixtures.ctx())
            assertEquals(type.name, Level.UNKNOWN, v.level)
            assertEquals(type.name, emptyList<Any>(), v.reasons)
        }
        val mod = meta(loaders = setOf(Loader.FORGE), versions = listOf("26.1")).copy(projectType = ProjectType.MOD)
        assertEquals(Level.BROKEN, checker().quick(mod, Fixtures.ctx()).level)
    }

    @Test fun `required dependency bundled in the mod's scanned jar is satisfied`() = runTest {
        val jarFile = JarBuilder().fabric(id = "modmenu", minecraft = ">=1.21")
            .clazz("com/terraformersmc/modmenu/ModMenu")
            .nested("META-INF/jars/placeholder-api.jar", JarBuilder().text("fabric.mod.json", """{"id":"placeholder-api","version":"2.4.0"}"""))
            .writeTo(tmp.newFile("modmenu.jar"))
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest(jarFile.readBytes()).joinToString("") { "%02x".format(it) }
        val dep = ModDependency(DependencyKind.REQUIRED, projectId = "eXts2L7r", modId = "placeholder-api", name = "Text Placeholder API")
        val m = meta(deps = listOf(dep), projectId = "mOgUt4GM").copy(sha1 = sha1)
        val c = checker()

        assertEquals(Level.BROKEN, c.quick(m, Fixtures.ctx()).level)
        c.deep(jarFile, Fixtures.ctx())
        val v = c.quick(m, Fixtures.ctx())
        assertEquals(Level.WORKS, v.level)
        val other = ModDependency(DependencyKind.REQUIRED, projectId = "P7dR8mSH", modId = "fabric-api", name = "Fabric API")
        assertEquals(Level.BROKEN, c.quick(m.copy(dependencies = listOf(dep, other)), Fixtures.ctx()).level)
    }

    @Test fun `fabric api modules bundled in the jar leave a store dependency on fabric api unsure`() = runTest {
        val jarFile = JarBuilder().fabric(id = "modmenu", minecraft = ">=1.21")
            .clazz("com/terraformersmc/modmenu/ModMenu")
            .nested("META-INF/jars/fabric-api-base.jar", JarBuilder().text("fabric.mod.json", """{"id":"fabric-api-base","version":"0.4.62"}"""))
            .nested("META-INF/jars/fabric-screen-api-v1.jar", JarBuilder().text("fabric.mod.json", """{"id":"fabric-screen-api-v1","version":"2.0.38"}"""))
            .nested("META-INF/jars/placeholder-api.jar", JarBuilder().text("fabric.mod.json", """{"id":"placeholder-api","version":"2.4.0"}"""))
            .writeTo(tmp.newFile("modmenu.jar"))
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest(jarFile.readBytes()).joinToString("") { "%02x".format(it) }
        val fabricApi = ModDependency(DependencyKind.REQUIRED, projectId = "P7dR8mSH")
        val m = meta(deps = listOf(fabricApi), projectId = "mOgUt4GM").copy(sha1 = sha1)
        val c = checker()
        c.deep(jarFile, Fixtures.ctx())

        assertEquals(Level.RISKY, c.quick(m, Fixtures.ctx()).level)
        val byId = ModDependency(DependencyKind.REQUIRED, projectId = "P7dR8mSH", modId = "fabric-api", name = "Fabric API")
        assertEquals(Level.RISKY, c.quick(m.copy(dependencies = listOf(byId)), Fixtures.ctx()).level)
        val placeholderById = ModDependency(DependencyKind.REQUIRED, projectId = "eXts2L7r")
        assertEquals(Level.RISKY, c.quick(m.copy(dependencies = listOf(fabricApi, placeholderById)), Fixtures.ctx()).level)
        val elsewhere = ModDependency(DependencyKind.REQUIRED, projectId = "AANobbMI", modId = "sodium")
        assertEquals(Level.BROKEN, c.quick(m.copy(dependencies = listOf(fabricApi, elsewhere)), Fixtures.ctx()).level)
    }

    @Test fun `fabric api modules bundled in the jar do not meet its own fabric api dependency in the deep scan`() = runTest {
        val jarFile = JarBuilder().text(
            "fabric.mod.json",
            """{"schemaVersion":1,"id":"modmenu","version":"13.0.0","depends":{"minecraft":">=1.21","fabric-api":"*"}}""",
        )
            .clazz("com/terraformersmc/modmenu/ModMenu")
            .nested("META-INF/jars/fabric-screen-api-v1.jar", JarBuilder().text("fabric.mod.json", """{"id":"fabric-screen-api-v1","version":"2.0.38"}"""))
            .writeTo(tmp.newFile("modmenu-deep.jar"))

        val v = checker().deep(jarFile, Fixtures.ctx())
        assertTrue(v.reasons.toString(), v.reasons.any { it.code == "missing_dependency" || it.code == "dependency_maybe_missing" })
    }

    @Test fun `worked history does not suppress active withMods broken rule`() = runTest {
        val sodium = meta(projectId = "AANobbMI")
        val history = FakeHistory(outcome(ModResult.WORKED, "AANobbMI"))
        val ctx = Fixtures.ctx(installed = listOf(Fixtures.installed("vk.jar", projectId = "JYQhtZtO")))
        val v = checker(history).quick(sodium, ctx)
        assertEquals(Level.BROKEN, v.level)
        assertTrue(v.reasons.any { it.code == "crashes_with_vulkanmod" })
    }
}

