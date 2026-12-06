package com.phonelauncher.compat

import com.phonelauncher.compat.rules.CompatRule
import com.phonelauncher.compat.rules.CompatRulesParser
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModSource.MODRINTH
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.isControllerMod
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BundledRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file = File("src/main/assets/compat/rules.json")
    private val rules = CompatRulesParser.parse(file.readText()).rules
    private val vulkanMod = Fixtures.installed("vulkanmod.jar", projectId = "JYQhtZtO")

    private val sources = mapOf(
        "pojav" to "https://web.archive.org/web/20241218040643/https://pojavlauncherteam.github.io/MODS-UNSUPPORTED.html",
        "vulkanmod" to "https://github.com/xCollateral/VulkanMod/wiki/Incompatible-mods",
        "amethyst" to "https://github.com/AngelAuraMC/Amethyst-Android/blob/",
        "lwjgl3ify" to "https://github.com/GTNewHorizons/lwjgl3ify/blob/",
        "crimson" to "https://",
    )

    @Test fun `every rule names its source and gives a reason`() {
        for (r in rules) {
            val prefix = r.id.substringBefore('-')
            val source = sources[prefix] ?: error("${r.id}: id must start with one of ${sources.keys}")
            assertTrue("${r.id}: ${r.source}", r.source.startsWith(source))
            assertTrue(r.id, r.reason.code.isNotBlank() && r.reason.fallbackText.isNotBlank())
        }
        sources.keys.forEach { s -> assertTrue("no rules from $s", rules.any { it.id.startsWith("$s-") }) }
    }

    @Test fun `no two rules match the same mod in the same situation`() {
        fun ids(r: CompatRule) = listOfNotNull(
            r.match.modrinthId?.let { "mr:$it" },
            r.match.modId?.let { "mod:$it" },
        )
        val clashes = rules.indices.flatMap { i ->
            (i + 1 until rules.size).mapNotNull { j ->
                val a = rules[i]
                val b = rules[j]
                val shared = ids(a).intersect(ids(b).toSet())
                if (shared.isNotEmpty() && a.appliesTo == b.appliesTo && a.match.versionRange == b.match.versionRange) {
                    "${a.id} / ${b.id} share $shared"
                } else null
            }
        }
        assertEquals(emptyList<String>(), clashes)
    }

    @Test fun `modrinth slugs only come with an id`() {
        rules.filter { it.match.modrinthSlug != null }.forEach { assertTrue(it.id, it.match.modrinthId != null) }
    }

    private suspend fun quick(
        source: ModSource,
        projectId: String,
        loader: Loader = Loader.FABRIC,
        minecraft: String = "1.21.1",
        version: String? = null,
        renderer: RendererId = RendererId.MOBILEGLUES,
        installed: List<InstalledMod> = emptyList(),
        modId: String? = null,
    ): CompatVerdict {
        val meta = ModMetadata(
            source, projectId = projectId, name = projectId, version = version, modId = modId,
            loaders = setOf(loader), gameVersions = listOf(minecraft),
        )
        val ctx = Fixtures.ctx(Fixtures.instance(loader, minecraft), renderer = renderer, installed = installed)
        return Fixtures.checker(tmp.newFolder(), rules = RulesSource { file.inputStream() }).quick(meta, ctx)
    }

    private fun CompatVerdict.codes() = reasons.map { it.code }

    @Test fun `pojav mekanism needs another renderer on gl4es only`() = runTest {
        val v = quick(MODRINTH, "Ce6I4WUE", Loader.NEOFORGE, renderer = RendererId.GL4ES)
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("needs_zink_or_angle"), v.codes())
        assertEquals(listOf<Fix>(Fix.SwitchRenderer(null)), v.fixes)
        assertEquals(Level.WORKS, quick(MODRINTH, "Ce6I4WUE", Loader.NEOFORGE, renderer = RendererId.ZINK).level)
    }

    @Test fun `pojav gun mod is risky only on 1_16_5`() = runTest {
        val v = quick(MODRINTH, "unlisted", Loader.FORGE, minecraft = "1.16.5", modId = "cgm")
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("broken_on_1_16_5"), v.codes())
        assertEquals(Level.WORKS, quick(MODRINTH, "unlisted", Loader.FORGE, minecraft = "1.19.4", modId = "cgm").level)
    }

    @Test fun `pojav distant horizons is risky from 2_0`() = runTest {
        assertEquals(listOf("distanthorizons_2_on_phones"), quick(MODRINTH, "uCdwusMi", version = "2.0.4").codes())
        assertEquals(Level.WORKS, quick(MODRINTH, "uCdwusMi", version = "1.6.11").level)
    }

    @Test fun `lwjgl3ify 1 is broken on 1_7_10 and says to update`() = runTest {
        suspend fun check(version: String): CompatVerdict {
            val meta = ModMetadata(MODRINTH, projectId = "eC4lt4Oy", modId = "lwjgl3ify", name = "lwjgl3ify", version = version,
                loaders = setOf(Loader.FORGE), gameVersions = listOf("1.7.10"))
            val ctx = Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.7.10"))
            return Fixtures.checker(tmp.newFolder(), rules = RulesSource { file.inputStream() }).quick(meta, ctx)
        }
        val v = check("1.5.7")
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("lwjgl3ify_1_needs_patch"), v.codes())
        assertEquals(listOf<Fix>(Fix.Advice("lwjgl3ify_update", "Update lwjgl3ify to version 2 or newer.")), v.fixes)
        assertEquals(Level.WORKS, check("2.1.18").level)
    }

    @Test fun `vulkanmod xaeros minimap crashes and suggests a map that works`() = runTest {
        val v = quick(MODRINTH, "1bokaNcj", installed = listOf(vulkanMod))
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("map_crashes_vulkanmod"), v.codes())
        assertEquals(listOf<Fix>(Fix.InstallMod("lfHFW1mp", "JourneyMap", MODRINTH)), v.fixes)
        assertEquals(Level.WORKS, quick(MODRINTH, "1bokaNcj").level)
    }

    @Test fun `vulkanmod iris is broken and points to beryl`() = runTest {
        val v = quick(MODRINTH, "YL57xq9U", installed = listOf(vulkanMod))
        assertEquals(Level.BROKEN, v.level)
        assertTrue(v.codes().toString(), "sodium_dependent_vulkanmod" in v.codes())
        assertTrue(Fix.InstallMod("rYeGeBaO", "Beryl", MODRINTH) in v.fixes)
    }

    @Test fun `vulkanmod continuity has no effect`() = runTest {
        val v = quick(MODRINTH, "1IjD5062", installed = listOf(vulkanMod))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("no_effect_vulkanmod"), v.codes())
    }

    @Test fun `sodium is risky on gl4es and works on mobileglues and zink`() = runTest {
        val old = quick(MODRINTH, "AANobbMI", version = "0.4.10", renderer = RendererId.GL4ES)
        assertEquals(Level.RISKY, old.level)
        assertEquals(listOf("engine_no_sodium"), old.codes())
        assertEquals(listOf<Fix>(Fix.SwitchRenderer(null)), old.fixes)
        assertEquals(Level.WORKS, quick(MODRINTH, "AANobbMI", version = "0.6.0", renderer = RendererId.MOBILEGLUES).level)
        assertEquals(listOf("sodium_terrain_mixins"), quick(MODRINTH, "AANobbMI", version = "0.6.0", renderer = RendererId.GL4ES).codes())
        val zink = quick(MODRINTH, "AANobbMI", version = "0.6.0", renderer = RendererId.ZINK)
        assertEquals(Level.WORKS, zink.level)
        assertEquals(emptyList<String>(), zink.codes())
    }

    @Test fun `nvidium is broken on phone gpus and vulkanmod is broken from 26_2`() = runTest {
        val adreno = Fixtures.device.copy(
            gpu = com.phonelauncher.core.model.GpuInfo(com.phonelauncher.core.model.GpuVendor.QUALCOMM_ADRENO, "Qualcomm", "Adreno 750", "OpenGL ES 3.2", 3, 2),
        )
        val nvidiumCtx = Fixtures.ctx(Fixtures.instance()).copy(device = adreno)
        val nvidiumMeta = ModMetadata(MODRINTH, projectId = "SfMw2IZN", modId = "nvidium", name = "Nvidium", loaders = setOf(Loader.FABRIC), gameVersions = listOf("1.21.1"))
        val checker = Fixtures.checker(tmp.newFolder(), rules = RulesSource { file.inputStream() })
        assertEquals(Level.BROKEN, checker.quick(nvidiumMeta, nvidiumCtx).level)

        assertEquals(Level.BROKEN, quick(MODRINTH, "JYQhtZtO", minecraft = "26.2").level)
        assertEquals(Level.WORKS, quick(MODRINTH, "JYQhtZtO", minecraft = "26.1").level)
        assertEquals(Level.BROKEN, quick(MODRINTH, "8BmcQJ2H", modId = "optifabric").level)
        assertEquals(Level.WORKS, quick(MODRINTH, "aC3cM3Vq", modId = "mousetweaks").level)
    }

    @Test fun `controller mods are broken across all versions without recommending controlify`() = runTest {
        for (mc in listOf("1.7.10", "1.12.2", "1.20.1", "1.21.1", "26.2", "26.3")) {
            val controlify = quick(MODRINTH, "DOUdJVEm", minecraft = mc, modId = "controlify")
            assertEquals("controlify $mc", Level.BROKEN, controlify.level)
            assertEquals(listOf("controller_mod_incompatible"), controlify.codes())
            assertEquals(emptyList<Fix>(), controlify.fixes)

            val controllable = quick(MODRINTH, "unlisted", Loader.FORGE, minecraft = mc, modId = "controllable")
            assertEquals("controllable $mc", Level.BROKEN, controllable.level)
            assertEquals(listOf("controller_mod_incompatible"), controllable.codes())
            assertEquals(emptyList<Fix>(), controllable.fixes)

            val midnight = quick(MODRINTH, "bXX9h73M", minecraft = mc, modId = "midnightcontrols")
            assertEquals("midnightcontrols $mc", Level.BROKEN, midnight.level)
            assertEquals(listOf("controller_mod_incompatible"), midnight.codes())
        }
        val touch = quick(MODRINTH, "U7KwGAnT", modId = "touchcontroller")
        assertEquals(Level.BROKEN, touch.level)
        assertEquals(listOf("touchcontroller_unsupported"), touch.codes())
        assertFalse(touch.isControllerMod)
        for ((pid, mid) in listOf(
            "G2K5sLls" to null,
            "9JC7AJmK" to null,
            "2emUKbOT" to "controllermod",
            "gUv10ywC" to "controllerx",
            "G0qQkeDZ" to "bettercontroller",
            "V41grD5J" to "stickshift",
            "unlisted" to "lambcontrols",
            "unlisted" to "joypadsplitscreenmod",
            "unlisted" to "joypad",
        )) {
            val v = quick(MODRINTH, pid, modId = mid)
            assertEquals("$pid/$mid", Level.BROKEN, v.level)
            assertEquals(listOf("controller_mod_incompatible"), v.codes())
            assertTrue("$pid/$mid", v.isControllerMod)
        }
    }

    @Test fun `every controller mod id is told apart as a controller mod`() = runTest {
        for (mid in listOf("controlify", "midnightcontrols", "midnightcontrols-extra", "lambcontrols", "controllable", "controllermod", "controllerx", "bettercontroller", "stickshift", "joypadsplitscreenmod", "joypad")) {
            val v = quick(MODRINTH, "unlisted", modId = mid)
            assertEquals(mid, Level.BROKEN, v.level)
            assertTrue(mid, v.isControllerMod)
        }
        for (pid in listOf("DOUdJVEm", "G2K5sLls", "9JC7AJmK", "kU5konWH", "bXX9h73M", "WajYWUam", "pjbihdv3", "MEVwCYsi", "7kjBitt0", "rbkIB5RL", "WXDXq4ba")) {
            assertTrue(pid, quick(MODRINTH, pid).isControllerMod)
        }
        assertFalse(quick(MODRINTH, "AANobbMI", modId = "sodium").isControllerMod)
    }

    @Test fun `gl-only render mods warn on native vulkan`() = runTest {
        val meta = ModMetadata(MODRINTH, projectId = "AANobbMI", modId = "sodium", name = "Sodium", loaders = setOf(Loader.FABRIC), gameVersions = listOf("26.3"))
        val ctx = Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3"), renderer = RendererId.NATIVE_VULKAN, api = com.phonelauncher.core.model.GraphicsApi.VULKAN)
        val v = Fixtures.checker(tmp.newFolder(), rules = RulesSource { file.inputStream() }).quick(meta, ctx)
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("opengl_on_vulkan"), v.codes())
    }

    @Test fun `amethyst old legacy4j is risky and fixed versions are not`() = runTest {
        assertEquals(listOf("legacy4j_old_controllers"), quick(MODRINTH, "gHvKJofA", version = "1.8.4").codes())
        assertEquals(Level.WORKS, quick(MODRINTH, "gHvKJofA", version = "1.8.5.2548.1").level)
    }
}
