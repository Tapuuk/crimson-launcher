package com.phonelauncher.compat

import com.phonelauncher.compat.testing.ElfBytes
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.Lwjgl3ify
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScannerVerdictTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun base() = JarBuilder().fabric().clazz("com/example/TestMod")

    private fun scan(jar: JarBuilder, ctx: CompatContext = Fixtures.ctx()): CompatVerdict = kotlinx.coroutines.runBlocking {
        Fixtures.checker(tmp.newFolder()).deep(jar.writeTo(tmp.newFile()), ctx)
    }

    private fun CompatVerdict.codes() = reasons.filter { it.level != Level.WORKS }.map { it.code }

    @Test fun `clean fabric mod works`() {
        val v = scan(base())
        assertEquals(v.reasons.toString(), Level.WORKS, v.level)
        assertTrue(v.reasons.any { it.code == "mod_size" && it.args["classes"] == "1" })
    }

    @Test fun `x86 only so is risky`() {
        val v = scan(base().file("natives/libfoo.so", ElfBytes.of(ElfBytes.X86_64)))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("pc_only_native"), v.codes())
    }

    @Test fun `arm64 so is fine`() {
        val v = scan(base().file("natives/arm64/libfoo.so", ElfBytes.of(ElfBytes.AARCH64)).file("natives/x64/libfoo.so", ElfBytes.of(ElfBytes.X86_64)))
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `arm32 only so is risky on a 64-bit phone`() {
        val v = scan(base().file("libfoo.so", ElfBytes.of(ElfBytes.ARM)))
        assertEquals(listOf("no_arm64_native"), v.codes())
    }

    @Test fun `dll only is risky`() {
        val v = scan(base().file("foo.dll", "MZ".toByteArray()).file("libfoo.dylib", byteArrayOf(1)))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("pc_only_native"), v.codes())
    }

    @Test fun `gl 4_5 refs are risky above renderer max 3_3`() {
        val jar = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL45", "org/lwjgl/opengl/GL11"))
        val v = scan(jar, Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3"))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("gl_version_too_high"), v.codes())
        assertEquals("4.5", v.reasons.first().args["needs"])
        assertEquals(listOf<Fix>(Fix.SwitchRenderer(RendererId.ZINK)), v.fixes)
    }

    @Test fun `gl 4_5 refs work with renderer max 4_6`() {
        val jar = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL45C"))
        assertEquals(Level.WORKS, scan(jar, Fixtures.ctx(maxGl = "4.6")).level)
        assertEquals(Level.RISKY, scan(jar, Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3")).level)
    }

    @Test fun `opengl refs on vulkan are risky`() {
        val jar = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL11"))
        val v = scan(jar, Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN))
        assertEquals(listOf("opengl_on_vulkan"), v.codes())
        assertEquals(listOf<Fix>(Fix.SwitchGraphicsApi(GraphicsApi.OPENGL)), v.fixes)
    }

    @Test fun `opengl refs with vulkanmod installed are risky`() {
        val jar = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL11"))
        val v = scan(jar, Fixtures.ctx(installed = listOf(Fixtures.installed("vulkanmod.jar", modId = "vulkanmod"))))
        assertEquals(listOf("opengl_on_vulkan"), v.codes())
        assertEquals(listOf<Fix>(Fix.DisableMods(listOf("vulkanmod.jar"))), v.fixes)
    }

    @Test fun `awt refs are risky`() {
        val v = scan(base().clazz("com/example/Ui", classRefs = listOf("java/awt/Frame")))
        assertEquals(listOf("desktop_ui"), v.codes())
    }

    @Test fun `awt colour, geometry and image classes are not flagged`() {
        val jar = base().clazz(
            "com/example/Gui",
            classRefs = listOf("java/awt/Color", "java/awt/Rectangle", "java/awt/Point", "java/awt/geom/Point2D", "java/awt/image/BufferedImage"),
        )
        assertEquals(Level.WORKS, scan(jar).level)
    }

    private fun launcherJar() = base()
        .text("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: com.example.desktop.LaunchWarn\r\n\r\n")
        .clazz("com/example/desktop/LaunchWarn", classRefs = listOf("javax/swing/JOptionPane", "com/example/desktop/util/Browse"))
        .clazz("com/example/desktop/util/Browse", classRefs = listOf("java/awt/Desktop"))

    @Test fun `awt reached only from Main-Class is ignored`() {
        assertEquals(Level.WORKS, scan(launcherJar()).level)
        assertEquals(listOf("desktop_ui"), scan(launcherJar().clazz("com/example/Other", classRefs = listOf("java/awt/Frame"))).codes())
    }

    @Test fun `awt in a Main-Class subpackage that Main-Class does not use is flagged`() {
        val jar = launcherJar().clazz("com/example/desktop/extra/Tray", classRefs = listOf("java/awt/SystemTray"))
        assertEquals(listOf("desktop_ui"), scan(jar).codes())
    }

    @Test fun `awt reached from Main-Class but also used by game code is flagged`() {
        val jar = launcherJar().clazz("com/example/Screen", classRefs = listOf("com/example/desktop/util/Browse"))
        assertEquals(listOf("desktop_ui"), scan(jar).codes())
    }

    @Test fun `controller libraries are risky`() {
        val v = scan(base().clazz("com/example/Pad", classRefs = listOf("net/java/games/input/Controller")))
        assertEquals(listOf("desktop_input"), v.codes())
    }

    private fun blaze3dMixinJar(id: String = "testmod") = JarBuilder()
        .text("fabric.mod.json", """{"id":"$id","version":"1","depends":{"minecraft":"1.21.x"},"mixins":["testmod.mixins.json"]}""")
        .text("testmod.mixins.json", """{"package":"com.example.mixin","client":["RenderSystemMixin"],"mixins":["OtherMixin"]}""")
        .clazz("com/example/mixin/RenderSystemMixin", mixinClasses = listOf("com/mojang/blaze3d/systems/RenderSystem"))
        .clazz("com/example/mixin/OtherMixin", mixinClasses = listOf("net/minecraft/world/World"))

    @Test fun `mixin into blaze3d is info only on opengl`() {
        val v = scan(blaze3dMixinJar())
        assertEquals(Level.WORKS, v.level)
        val r = v.reasons.single { it.code == "rewrites_rendering" }
        assertEquals(Level.WORKS, r.level)
        assertEquals("testmod.mixins.json", r.args["configs"])
        assertEquals("info", r.detail)
    }

    @Test fun `mixin into blaze3d is risky on vulkan`() {
        val v = scan(blaze3dMixinJar(), Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("rewrites_rendering"), v.codes())
    }

    @Test fun `mixin into blaze3d is risky with vulkanmod installed`() {
        val v = scan(blaze3dMixinJar(), Fixtures.ctx(installed = listOf(Fixtures.installed("vk.jar", projectId = "JYQhtZtO"))))
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("rewrites_rendering"), v.codes())
    }

    @Test fun `vulkanmod's own render mixins are not flagged`() {
        val v = scan(blaze3dMixinJar(id = "vulkanmod"), Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN))
        assertTrue(v.reasons.none { it.code == "rewrites_rendering" })
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `mixin package name alone does not count as touching rendering`() {
        val jar = JarBuilder()
            .text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"mixins":["t.mixins.json"]}""")
            .text("t.mixins.json", """{"package":"net.minecraft.client.render.mixin","mixins":["Harmless"]}""")
            .clazz("net/minecraft/client/render/mixin/Harmless", strings = listOf("Lnet/minecraft/world/World;"))
        val v = scan(jar, Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN))
        assertTrue(v.reasons.none { it.code == "rewrites_rendering" })
    }

    private fun oneMixinJar(mixinClasses: List<String> = emptyList(), mixinTargets: List<String> = emptyList(), strings: List<String> = emptyList()) = JarBuilder()
        .text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"mixins":["t.mixins.json"]}""")
        .text("t.mixins.json", """{"package":"org.ex.mixin","client":["M"]}""")
        .clazz("org/ex/mixin/M", strings = strings, mixinClasses = mixinClasses, mixinTargets = mixinTargets)

    private fun rewritesRendering(jar: JarBuilder) =
        scan(jar, Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN)).reasons.any { it.code == "rewrites_rendering" }

    @Test fun `hud mixin that calls RenderSystem is not a render mixin`() {
        val jar = oneMixinJar(
            mixinClasses = listOf("net/minecraft/class_329"),
            strings = listOf("com/mojang/blaze3d/systems/RenderSystem", "net/minecraft/client/renderer/GameRenderer"),
        )
        assertFalse(rewritesRendering(jar))
    }

    @Test fun `intermediary render mixins are found by class and by target string`() {
        assertTrue(rewritesRendering(oneMixinJar(mixinClasses = listOf("net/minecraft/class_761"))))
        assertTrue(rewritesRendering(oneMixinJar(mixinClasses = listOf("net/minecraft/class_757"))))
        assertTrue(rewritesRendering(oneMixinJar(mixinTargets = listOf("net.minecraft.class_846\$class_851"))))
        assertFalse(rewritesRendering(oneMixinJar(mixinClasses = listOf("net/minecraft/class_7610"))))
    }

    @Test fun `mojang render mixins are found`() {
        assertTrue(rewritesRendering(oneMixinJar(mixinClasses = listOf("net/minecraft/client/renderer/LevelRenderer"))))
        assertTrue(rewritesRendering(oneMixinJar(mixinTargets = listOf("net/minecraft/client/renderer/chunk/SectionRenderDispatcher"))))
        assertFalse(rewritesRendering(oneMixinJar(mixinClasses = listOf("net/minecraft/client/gui/Gui"))))
    }

    @Test fun `mixin config from manifest and forge toml`() {
        val jar = JarBuilder()
            .text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[1.21.1,1.22)"))
            .text("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMixinConfigs: forgemod.mixins.json\r\nImplementation-Version: 2.0\r\n\r\n")
            .text("forgemod.mixins.json", """{"package":"org.ex.mixin","mixins":["LevelRendererMixin"]}""")
            .clazz("org/ex/mixin/LevelRendererMixin", mixinTargets = listOf("net.minecraft.client.renderer.LevelRenderer"))
        val v = scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE)))
        assertEquals(Level.WORKS, v.level)
        assertEquals("info", v.reasons.single { it.code == "rewrites_rendering" }.detail)
    }

    @Test fun `java 25 classes on java 21 are broken`() {
        val v = scan(base().clazz("com/example/New", major = 69))
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("java_too_new"), v.codes())
        assertEquals("25", v.reasons.first().args["needs"])
        assertEquals(listOf<Fix>(Fix.SwitchRuntime(25)), v.fixes)
    }

    private fun gtMod() = JarBuilder()
        .text("mcmod.info", """[{"modid":"gtmod","name":"GT Mod","version":"1.0","mcversion":"1.7.10"}]""")
        .clazz("gt/Mod", major = 61)

    private val forge1710 = Fixtures.instance(Loader.FORGE, "1.7.10").copy(javaMajorVersion = 8)

    @Test fun `java 17 classes on 1_7_10 without lwjgl3ify ask for lwjgl3ify`() {
        val v = scan(gtMod(), Fixtures.ctx(forge1710, java = 8))
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("java_too_new_lwjgl3ify"), v.codes())
        assertEquals("17", v.reasons.first().args["needs"])
        assertEquals(listOf(Lwjgl3ify.fix()), v.fixes)
    }

    @Test fun `java 17 classes on 1_7_10 with lwjgl3ify installed are fine`() {
        val lwjgl3ify = Fixtures.installed("lwjgl3ify-3.1.0.jar", modId = "lwjgl3ify")
        val v = scan(gtMod(), Fixtures.ctx(forge1710, java = 8, installed = listOf(lwjgl3ify)))
        assertEquals(Level.WORKS, v.level)
        assertTrue(v.codes().isEmpty())
    }

    @Test fun `java 25 classes on 1_7_10 with lwjgl3ify ask for java 25`() {
        val lwjgl3ify = Fixtures.installed("lwjgl3ify-3.1.0.jar", projectId = Lwjgl3ify.MODRINTH_ID)
        val v = scan(gtMod().clazz("gt/New", major = 69), Fixtures.ctx(forge1710, java = 8, installed = listOf(lwjgl3ify)))
        assertEquals(listOf("java_too_new"), v.codes())
        assertEquals(listOf<Fix>(Fix.SwitchRuntime(25)), v.fixes)
    }

    @Test fun `java 17 classes on 1_7_10 with only lwjgl3ify 1 ask to update it`() {
        val old = Fixtures.installed("lwjgl3ify-1.5.7.jar", modId = "lwjgl3ify")
            .let { it.copy(metadata = it.metadata!!.copy(version = "1.5.7")) }
        val v = scan(gtMod(), Fixtures.ctx(forge1710, java = 8, installed = listOf(old)))
        assertEquals(listOf("java_too_new_lwjgl3ify"), v.codes())
        assertEquals(listOf<Fix>(Fix.UpdateMod("lwjgl3ify-1.5.7.jar", Lwjgl3ify.MODRINTH_ID)), v.fixes)
    }

    @Test fun `the lwjgl3ify jar itself is fine on 1_7_10`() {
        val jar = JarBuilder()
            .text("mcmod.info", """[{"modid":"lwjgl3ify","name":"lwjgl3ify","version":"3.1.0","mcversion":"1.7.10"}]""")
            .clazz("me/eigenraven/lwjgl3ify/Lwjgl3ify", major = 52)
            .clazz("me/eigenraven/lwjgl3ify/relauncher/Java17", major = 61)
        assertTrue(scan(jar, Fixtures.ctx(forge1710, java = 8)).codes().none { it.startsWith("java_too_new") })
    }

    @Test fun `newer classes under META-INF versions are ignored`() {
        val v = scan(base().clazz("META-INF/versions/25/com/example/New", major = 69))
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `java 25 classes only in a nested library are risky`() {
        val v = scan(base().nested("META-INF/jars/lib.jar", JarBuilder().clazz("lib/New", major = 69)))
        assertEquals(listOf("java_too_new_library"), v.codes())
    }

    @Test fun `declared java requirement too high is broken`() {
        val jar = JarBuilder().text("fabric.mod.json", """{"id":"t","version":"1","depends":{"java":">=25"}}""").clazz("t/A")
        val v = scan(jar)
        assertEquals(listOf("java_too_new"), v.codes())
        assertEquals(listOf<Fix>(Fix.SwitchRuntime(25)), v.fixes)
    }

    @Test fun `missing dependency is broken`() {
        val jar = base().fabric(extra = ""","sodium":">=0.5"""")
        val v = scan(jar, Fixtures.ctx(installed = listOf(Fixtures.installed("lithium.jar", modId = "lithium"))))
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("missing_dependency"), v.codes())
        assertEquals("a required mod (sodium)", v.reasons.first().args["mod"])
    }

    @Test fun `a missing dependency keeps its mod id for a lookup`() {
        val missing = { id: String ->
            scan(base().fabric(extra = ""","$id":"*"""")).reasons.single { it.code == "missing_dependency" }.args[CompatReason.MISSING_MOD_ID]
        }
        assertEquals("sodium", missing("sodium"))
        assertEquals("the old id of Fabric API", "fabric-api", missing("fabric"))
    }

    @Test fun `mixinextras comes with fabric loader 0_15 and newer`() {
        val jar = base().fabric(extra = ""","mixinextras":">=0.3.2"""")
        val loader = { version: String? -> Fixtures.ctx(Fixtures.instance().copy(loaderVersion = version)) }
        assertEquals(Level.WORKS, scan(jar, loader("0.16.14")).level)
        assertEquals(Level.WORKS, scan(jar, loader("1.0.0")).level)
        assertEquals(listOf("missing_dependency"), scan(jar, loader("0.14.25")).codes())
        assertEquals(listOf("missing_dependency"), scan(jar, loader(null)).codes())
    }

    @Test fun `missing dependency is only risky when an installed mod is unidentified`() {
        val jar = base().fabric(extra = ""","sodium":"*"""")
        val v = scan(jar, Fixtures.ctx(installed = listOf(Fixtures.installed("mystery.jar"))))
        assertEquals(listOf("dependency_maybe_missing"), v.codes())
    }

    @Test fun `dependency bundled in a nested jar is satisfied`() {
        val jar = base().fabric(extra = ""","fabric-api":"*"""")
            .nested("META-INF/jars/fabric-api-base.jar", JarBuilder().text("fabric.mod.json", """{"id":"fabric-api","version":"0.100.0"}"""))
        assertEquals(Level.WORKS, scan(jar).level)
    }

    @Test fun `forge jarjar metadata artifacts count as bundled`() {
        val toml = """
            modLoader="javafml"
            loaderVersion="[47,)"
            [[mods]]
            modId="needslib"
            version="1.0"
            [[dependencies.needslib]]
            modId="kotlinforforge"
            mandatory=true
            versionRange="[4,)"
            [[dependencies.needslib]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.20.1,1.20.2)"
        """.trimIndent()
        val metadata = """{"jars":[{"identifier":{"group":"thedarkcolour","artifact":"kotlinforforge"},"version":{"range":"[4,)","artifactVersion":"4.11.0"},"path":"META-INF/jarjar/kff.jar","isObfuscated":false}]}"""
        val jar = JarBuilder().text("META-INF/mods.toml", toml).clazz("com/example/NeedsLib")
            .text("META-INF/jarjar/metadata.json", metadata)
        val ctx = Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.20.1"), java = 17)
        assertEquals(emptyList<String>(), scan(jar, ctx).codes())
        val without = JarBuilder().text("META-INF/mods.toml", toml).clazz("com/example/NeedsLib")
        assertEquals(listOf("missing_dependency"), scan(without, ctx).codes())
    }

    @Test fun `neoforge for 1_21_1 loads mods that ask for 1_21 the way its loader does`() {
        val toml = """
            modLoader="javafml"
            loaderVersion="*"
            [[mods]]
            modId="iris"
            version="1.8.14"
            [[dependencies.iris]]
            modId="minecraft"
            type="required"
            versionRange="[1.21,1.21.1)"
        """.trimIndent()
        val jar = { JarBuilder().text("META-INF/neoforge.mods.toml", toml).clazz("net/irisshaders/Iris") }
        assertTrue(scan(jar(), Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE, "1.21.1"))).codes().none { it.contains("minecraft_version") })
        assertEquals(listOf("wrong_minecraft_version"), scan(jar(), Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE, "1.21.4"))).codes())
    }

    /** Zoomify-style universal jar: NeoForge metadata first in the zip, needing a library Fabric doesn't use. */
    private fun universal() = JarBuilder()
        .text(
            "META-INF/neoforge.mods.toml",
            """
            modLoader="kotlinforforge"
            loaderVersion="[5,)"
            [[mods]]
            modId="zoomify"
            version="2.17.0"
            [[dependencies.zoomify]]
            modId="kotlinlangforge"
            type="required"
            [[dependencies.zoomify]]
            modId="neoforge"
            type="required"
            """.trimIndent(),
        )
        .fabric(id = "zoomify", extra = ""","fabric-language-kotlin":">=1.12"""")
        .clazz("dev/isxander/zoomify/Zoomify")

    @Test fun `multi-loader jar is checked only against its descriptor for the instance's loader`() {
        val flk = listOf(Fixtures.installed("flk.jar", modId = "fabric-language-kotlin"))
        val fabric = scan(universal(), Fixtures.ctx(installed = flk))
        assertEquals(fabric.reasons.toString(), Level.WORKS, fabric.level)
        val quilt = scan(universal(), Fixtures.ctx(Fixtures.instance(Loader.QUILT), installed = flk))
        assertEquals(quilt.reasons.toString(), emptyList<String>(), quilt.codes())
        val neo = scan(universal(), Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE), installed = flk))
        assertEquals(listOf("missing_dependency"), neo.codes())
        assertEquals("a required mod (kotlinlangforge)", neo.reasons.first { it.code == "missing_dependency" }.args["mod"])
    }

    @Test fun `dependency satisfied by installed mod through alias`() {
        val jar = base().fabric(extra = ""","fabric-api":"*"""")
        val v = scan(jar, Fixtures.ctx(Fixtures.instance(Loader.QUILT), installed = listOf(Fixtures.installed("qfapi.jar", modId = "quilted_fabric_api"))))
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `breaks entry against an installed mod is broken`() {
        val jar = JarBuilder().text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"breaks":{"optifabric":"*"}}""").clazz("t/A")
        val v = scan(jar, Fixtures.ctx(installed = listOf(Fixtures.installed("optifabric.jar", modId = "optifabric"))))
        assertEquals(listOf("conflicting_mod"), v.codes())
        assertEquals(listOf<Fix>(Fix.DisableMods(listOf("optifabric.jar"))), v.fixes)
    }

    @Test fun `breaks entry against an installed version it can't read is not a certain conflict`() {
        val jar = JarBuilder().text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"breaks":{"sodium":"<0.5.0"}}""").clazz("t/A")
        val sodium = Fixtures.installed("sodium.jar", modId = "sodium").let { it.copy(metadata = it.metadata!!.copy(version = "unknown-dev")) }
        val v = scan(jar, Fixtures.ctx(installed = listOf(sodium)))
        assertTrue(v.level != Level.BROKEN)
    }

    @Test fun `breaks entry against normalized mc-prefixed version does not false-positive`() {
        val jar = JarBuilder().text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"breaks":{"sodium":"<0.5.0"}}""").clazz("t/A")
        val sodium = Fixtures.installed("sodium.jar", modId = "sodium").let { it.copy(metadata = it.metadata!!.copy(version = "mc1.20.1-0.5.3")) }
        val v = scan(jar, Fixtures.ctx(installed = listOf(sodium)))
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `forge reads mods toml over a leftover mcmod info`() {
        val toml = """
            modLoader="javafml"
            loaderVersion="[47,)"
            license="MIT"
            [[mods]]
            modId="both"
            version="1.0"
            [[dependencies.both]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.20.1,1.21)"
            [[dependencies.both]]
                modId="geckolib"
                mandatory=true
                versionRange="[4.0,)"
        """.trimIndent()
        val jar = JarBuilder()
            .text("mcmod.info", """[{"modid":"both","name":"Both","version":"1.0","mcversion":"1.12.2"}]""")
            .text("META-INF/mods.toml", toml)
            .clazz("both/Mod", major = 61)
        val v = scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.20.1"), java = 17))
        assertEquals(listOf("missing_dependency"), v.codes())
    }

    @Test fun `forge mod on fabric is wrong loader`() {
        val jar = JarBuilder().text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[1.21.1,1.22)")).clazz("org/ex/ForgeMod")
        val v = scan(jar)
        assertEquals(Level.BROKEN, v.level)
        assertTrue(v.codes().contains("wrong_loader"))
    }

    @Test fun `fabric jar in forge 1_20_1 runs through sinytra connector when it is installed`() {
        val forge = Fixtures.instance(Loader.FORGE, "1.20.1")
        val without = scan(base(), Fixtures.ctx(forge)).codes()
        assertTrue(without.toString(), "wrong_loader" in without)
        val with = scan(base(), Fixtures.ctx(forge, installed = listOf(Fixtures.installed("connector.jar", modId = "connectormod")))).codes()
        assertTrue(with.toString(), "through_connector" in with)
        assertFalse(with.toString(), "wrong_loader" in with)
    }

    @Test fun `forge mod on forge works and resolves jarVersion`() {
        val jar = JarBuilder().text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[1.21.1,1.22)")).clazz("org/ex/ForgeMod")
        assertEquals(Level.WORKS, scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE))).level)
    }

    @Test fun `neoforge toml with required dependency`() {
        val toml = """
            modLoader = "javafml"
            loaderVersion = "[4,)"
            [[mods]]
            modId = "neomod"
            version = "1.0"
            [[dependencies.neomod]]
                modId = "neoforge"
                type = "required"
                versionRange = "[21.1,)"
            [[dependencies.neomod]]
                modId = "minecraft"
                type = "required"
                versionRange = "[1.21.1]"
            [[dependencies.neomod]]
                modId = "jei"
                type = "required"
                versionRange = "[19,)"
        """.trimIndent()
        val jar = JarBuilder().text("META-INF/neoforge.mods.toml", toml).clazz("org/neo/Mod")
        val ctx = Fixtures.ctx(Fixtures.instance(Loader.NEOFORGE), installed = listOf(Fixtures.installed("other.jar", modId = "other")))
        assertEquals(listOf("missing_dependency"), scan(jar, ctx).codes())
        assertEquals("wrong_loader", scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE))).codes().first())
    }

    @Test fun `unparseable minecraft range is unknown, not works`() {
        val v = scan(JarBuilder().fabric(minecraft = ">=banana").clazz("a/B"))
        assertEquals(Level.UNKNOWN, v.level)
        assertEquals(listOf("minecraft_version_unclear"), v.codes())
        val toml = JarBuilder().text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[\${mc},)")).clazz("org/ex/ForgeMod")
        assertEquals(Level.UNKNOWN, scan(toml, Fixtures.ctx(Fixtures.instance(Loader.FORGE))).level)
    }

    @Test fun `dependency on another mod in the same jar is satisfied`() {
        val toml = """
            modLoader="javafml"
            loaderVersion="[52,)"
            [[mods]]
            modId="core"
            version="1"
            [[mods]]
            modId="addon"
            version="1"
            [[dependencies.addon]]
                modId="core"
                mandatory=true
                versionRange="[1,)"
            [[dependencies.addon]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.21.1,1.22)"
        """.trimIndent()
        val jar = JarBuilder().text("META-INF/mods.toml", toml).clazz("org/ex/Core")
        val ctx = Fixtures.ctx(Fixtures.instance(Loader.FORGE), installed = listOf(Fixtures.installed("other.jar", modId = "other")))
        assertEquals(Level.WORKS, scan(jar, ctx).level)
    }

    @Test fun `wrong minecraft version is broken`() {
        val v = scan(JarBuilder().fabric(minecraft = "1.20.x").clazz("a/B"))
        assertEquals(Level.BROKEN, v.level)
        assertEquals(listOf("wrong_minecraft_version"), v.codes())
    }

    @Test fun `jar range excluding the instance version is broken`() {
        val v = scan(JarBuilder().fabric(minecraft = "~1.21").clazz("a/B"), Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3")))
        assertEquals(listOf("wrong_minecraft_version"), v.codes())
    }

    @Test fun `fabric open ended range includes the new 26 versions`() {
        val v = scan(JarBuilder().fabric(minecraft = ">=1.21").clazz("a/B"), Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3")))
        assertEquals(Level.WORKS, v.level)
        assertEquals(emptyList<String>(), v.codes())
    }

    @Test fun `forge range ending before 1_21 excludes 1_21_1`() {
        val jar = JarBuilder().text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[1.20,1.21)")).clazz("org/ex/ForgeMod")
        assertEquals(listOf("wrong_minecraft_version"), scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.21.1"))).codes())
    }

    @Test fun `wrong minecraft version in mods toml is broken`() {
        val jar = JarBuilder().text("META-INF/mods.toml", FORGE_TOML.replace("MC", "[1.20.1,1.20.2)")).clazz("org/ex/ForgeMod")
        assertEquals(listOf("wrong_minecraft_version"), scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE))).codes())
    }

    @Test fun `forge 1_16 starts mods whose minecraft range leaves it out`() {
        val toml = """
            modLoader="javafml"
            loaderVersion="*"
            [[mods]]
            modId="addon"
            version="1.0"
            [[dependencies.addon]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.16.4,1.16.5)"
        """.trimIndent()
        val jar = { JarBuilder().text("META-INF/mods.toml", toml).clazz("org/ex/Addon", major = 52) }
        val v = scan(jar(), Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.16.5"), java = 8))
        assertEquals(listOf("minecraft_version_maybe_wrong"), v.codes())
        assertEquals(Level.RISKY, v.level)
        assertEquals(listOf("wrong_minecraft_version"), scan(jar(), Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.18.2"))).codes())
    }

    @Test fun `legacy forge mcmod info`() {
        val jar = JarBuilder().text("mcmod.info", """[{"modid":"old","name":"Old","version":"1","mcversion":"1.12.2"}]""").clazz("old/Mod", major = 52)
        assertEquals(Level.WORKS, scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.12.2"), java = 8)).level)
        val mismatch = scan(jar, Fixtures.ctx(Fixtures.instance(Loader.FORGE, "1.7.10"), java = 8))
        assertEquals(Level.RISKY, mismatch.level)
        assertEquals(listOf("minecraft_version_maybe_wrong"), mismatch.codes())
    }

    @Test fun `jar without metadata is unknown`() {
        assertEquals(Level.UNKNOWN, scan(JarBuilder().clazz("a/B")).level)
    }

    @Test fun `not a zip is broken`() {
        val file = tmp.newFile("junk.jar").apply { writeText("this is not a zip at all, just text") }
        val v = kotlinx.coroutines.runBlocking { Fixtures.checker(tmp.newFolder()).deep(file, Fixtures.ctx()) }
        assertEquals(Level.BROKEN, v.level)
        assertEquals("not_a_jar", v.reasons.first().code)
    }

    @Test fun `vanilla instance cannot run mods`() {
        assertEquals(listOf("needs_loader"), scan(base(), Fixtures.ctx(Fixtures.instance(Loader.VANILLA))).codes())
    }

    @Test fun `scan stops at the time limit with a partial unknown result`() = runTest {
        var now = 0L
        val clock = com.phonelauncher.compat.scan.ScanClock { now.also { now += 1_000_000_000L } }
        val jar = base().apply { repeat(50) { clazz("com/example/C$it") } }.writeTo(tmp.newFile("big.jar"))
        val v = Fixtures.checker(tmp.newFolder(), clock = clock).deep(jar, Fixtures.ctx())
        assertEquals(Level.UNKNOWN, v.level)
        assertTrue(v.reasons.any { it.code == "scan_timeout" })
        assertTrue(now <= 10_000_000_000L)
    }

    @Test fun `timeout keeps findings already made`() = runTest {
        var now = 0L
        val clock = com.phonelauncher.compat.scan.ScanClock { now.also { now += 20_000_000L } }
        val jar = JarBuilder().fabric().clazz("a/Ui", classRefs = listOf("java/awt/Frame")).apply { repeat(500) { clazz("a/C$it") } }
            .writeTo(tmp.newFile("big2.jar"))
        val v = Fixtures.checker(tmp.newFolder(), clock = clock).deep(jar, Fixtures.ctx())
        assertEquals(Level.RISKY, v.level)
        assertTrue(v.reasons.any { it.code == "scan_timeout" })
    }

    @Test fun `zip order independence for non-mixin json and manifest main class`() {
        val jar = JarBuilder()
            .text("custom-mix.json", """{"package":"org.ex.mixin","mixins":["RenderMixin"]}""")
            .clazz("org/ex/mixin/RenderMixin", mixinClasses = listOf("com/mojang/renderpearl/Pearl"))
            .clazz("com/example/desktop/LaunchWarn", classRefs = listOf("javax/swing/JOptionPane"))
            .text("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: com.example.desktop.LaunchWarn\r\nMixinConfigs: custom-mix.json\r\n\r\n")
            .fabric()
        val v = scan(jar)
        assertEquals(Level.WORKS, v.level)
        assertTrue(v.reasons.any { it.code == "rewrites_rendering" })
    }

    @Test fun `gl capabilities guard, headless desktop guard, shaded awt, and sdl3 26_3 exemption`() {
        val guardedGl = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL45", "org/lwjgl/opengl/GLCapabilities"))
        assertEquals(Level.WORKS, scan(guardedGl, Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3")).level)

        val headlessDesktop = base().clazz("com/example/Open", classRefs = listOf("java/awt/Desktop", "java/awt/GraphicsEnvironment"))
        assertEquals(Level.WORKS, scan(headlessDesktop).level)

        val shaded = base().clazz("org/apache/commons/Gui", classRefs = listOf("java/awt/Frame"))
        assertEquals(Level.WORKS, scan(shaded).level)

        val sdl3 = JarBuilder().fabric(minecraft = ">=1.21").clazz("com/example/Pad", classRefs = listOf("org/lwjgl/sdl/SDLGamepad"))
        assertEquals(listOf("desktop_input"), scan(sdl3, Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "1.21.1"))).codes())
        assertEquals(Level.WORKS, scan(sdl3, Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3"))).level)
    }

    @Test fun `separate native stems, desktop glibc aarch64, optifine tweaker, and desktop frameworks`() {
        val mixedStems = base()
            .file("natives/libfoo.so.1", ElfBytes.of(ElfBytes.AARCH64))
            .file("natives/libbar.so", ElfBytes.of(ElfBytes.X86_64))
        assertEquals(listOf("pc_only_native"), scan(mixedStems).codes())

        val glibcHeader = ElfBytes.of(ElfBytes.AARCH64) + "ld-linux-aarch64.so.1\u0000libc.so.6\u0000".toByteArray()
        val glibcJar = base().file("natives/libdesktop.so", glibcHeader)
        assertEquals(listOf("pc_only_native"), scan(glibcJar).codes())

        val optifine = JarBuilder().clazz("optifine/OptiFineTweaker")
        val optiFacts = com.phonelauncher.compat.scan.JarScanner { System.nanoTime() }.scan(optifine.writeTo(tmp.newFile()))
        assertEquals(listOf("optifine"), optiFacts.descriptors.mapNotNull { it.modId })

        val cefJar = base().clazz("com/example/Browser", classRefs = listOf("org/cef/CefApp"))
        assertEquals(listOf("desktop_native_framework"), scan(cefJar).codes())
    }

    @Test fun `large glibc aarch64 and arm32 natives past 64KB are flagged, bionic is allowed`() {
        val pad = ByteArray(80 * 1024)
        val largeGlibcArm64 = ElfBytes.of(ElfBytes.AARCH64) + pad + "GLIBC_2.34\u0000libm.so.6\u0000".toByteArray()
        assertEquals(listOf("pc_only_native"), scan(base().file("natives/libbig.so", largeGlibcArm64)).codes())

        val largeGlibcArm32 = ElfBytes.of(ElfBytes.ARM) + pad + "ld-linux-armhf.so.3\u0000libc.so.6\u0000".toByteArray()
        assertEquals(listOf("pc_only_native"), scan(base().file("natives/libbig32.so", largeGlibcArm32), Fixtures.ctx().copy(device = Fixtures.device.copy(is64Bit = false))).codes())

        val largeBionic = ElfBytes.of(ElfBytes.AARCH64) + pad + "libandroid.so\u0000liblog.so\u0000".toByteArray()
        assertEquals(Level.WORKS, scan(base().file("natives/libok.so", largeBionic)).level)
    }

    @Test fun `nativeStem strips OS and ABI tokens, exempts fallback natives and android input natives`() {
        val multiOs = base()
            .file("natives/libfoo-android-arm64-v8a.so", ElfBytes.of(ElfBytes.AARCH64))
            .file("natives/foo-windows-x64.dll", "MZ".toByteArray())
            .file("natives/libfoo-macos-universal.dylib", byteArrayOf(1))
        assertEquals(Level.WORKS, scan(multiOs).level)

        val fallback = base()
            .file("META-INF/native/libnetty_transport_native_epoll_x86_64.so", ElfBytes.of(ElfBytes.X86_64))
            .file("META-INF/native/jansi-x64.dll", "MZ".toByteArray())
        assertEquals(Level.WORKS, scan(fallback).level)

        val androidSdl2 = base()
            .file("natives/libsdl2-android-arm64.so", ElfBytes.of(ElfBytes.AARCH64))
            .file("natives/sdl2-windows-x64.dll", "MZ".toByteArray())
        assertEquals(Level.WORKS, scan(androidSdl2).level)

        val phone32 = Fixtures.ctx().copy(device = Fixtures.device.copy(is64Bit = false))
        assertEquals(listOf("pc_only_native"), scan(base().file("natives/libfoo.so", ElfBytes.of(ElfBytes.AARCH64)), phone32).codes())
        assertEquals(listOf("pc_only_native", "desktop_input"), scan(androidSdl2, phone32).codes())
        val androidSdl2Arm32 = base()
            .file("natives/libsdl2-android-armv7.so", ElfBytes.of(ElfBytes.ARM))
            .file("natives/sdl2-windows-x64.dll", "MZ".toByteArray())
        assertEquals(Level.WORKS, scan(androidSdl2Arm32, phone32).level)
    }

    @Test fun `GLCapabilities in another class guards GL4x calls across the jar`() {
        val jar = base()
            .clazz("com/example/Caps", classRefs = listOf("org/lwjgl/opengl/GLCapabilities"))
            .clazz("com/example/FastPath", classRefs = listOf("org/lwjgl/opengl/GL45"))
        assertEquals(Level.WORKS, scan(jar, Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3")).level)
    }

    @Test fun `relocated shaded AWT and guarded Desktop or Toolkit are not flagged`() {
        val relocated = base().clazz("com/example/shadow/org/apache/commons/Gui", classRefs = listOf("java/awt/Frame"))
        assertEquals(Level.WORKS, scan(relocated).level)

        val desktopGuarded = base().clazz("com/example/Links", classRefs = listOf("java/awt/Desktop"), strings = listOf("isDesktopSupported"))
        assertEquals(Level.WORKS, scan(desktopGuarded).level)

        val toolkitGuarded = base().clazz("com/example/Clip", classRefs = listOf("java/awt/Toolkit", "java/awt/GraphicsEnvironment"))
        assertEquals(Level.WORKS, scan(toolkitGuarded).level)
    }

    @Test fun `FFM and unguarded WGL are flagged while OS-guarded WGL is not`() {
        val ffm = base().clazz("com/example/Native", classRefs = listOf("java/lang/foreign/Arena"))
        assertEquals(listOf("desktop_native_framework"), scan(ffm).codes())

        val wgl = base().clazz("com/example/WinGl", classRefs = listOf("org/lwjgl/opengl/WGL"))
        assertEquals(listOf("desktop_native_framework"), scan(wgl).codes())

        val guardedWgl = base().clazz("com/example/WinGl", classRefs = listOf("org/lwjgl/opengl/WGL", "org/lwjgl/system/Platform"))
        assertEquals(Level.WORKS, scan(guardedWgl).level)
    }

    @Test fun `explicit WORKS rule suppresses deep scan heuristic`() = runTest {
        val rulesJson = """
            {
              "schemaVersion": 2,
              "rules": [
                {
                  "id": "override-safe",
                  "match": {"modId": "safeawt"},
                  "verdict": "WORKS",
                  "reason": {"code": "verified_safe", "fallbackText": "Verified safe on phones."},
                  "source": "https://example.com/safe"
                }
              ]
            }
        """.trimIndent()
        val jar = JarBuilder().fabric(id = "safeawt", minecraft = "1.21.x").clazz("com/example/Ui", classRefs = listOf("java/awt/Frame"))
        val checker = Fixtures.checker(tmp.newFolder(), rules = com.phonelauncher.compat.rules.RulesSource { rulesJson.byteInputStream() })
        val v = checker.deep(jar.writeTo(tmp.newFile()), Fixtures.ctx())
        assertEquals(Level.WORKS, v.level)
    }

    @Test fun `case-insensitive modId matching and old_jna_bundled detection`() {
        val jar = JarBuilder()
            .text("fabric.mod.json", """{"id":"TestMod","version":"1","depends":{"minecraft":"1.21.x","JEI":"*"}}""")
            .clazz("t/A")
        val v = scan(jar, Fixtures.ctx(installed = listOf(Fixtures.installed("jei.jar", modId = "jei"))))
        assertEquals(Level.WORKS, v.level)

        val oldJna = base().text("META-INF/maven/net.java.dev.jna/jna/pom.properties", "version=4.5.2\n")
        assertEquals(listOf("old_jna_bundled"), scan(oldJna).codes())

        val newJna = base().text("META-INF/maven/net.java.dev.jna/jna/pom.properties", "version=5.14.0\n")
        assertEquals(Level.WORKS, scan(newJna).level)
    }

    @Test fun `normalizeModVersion does not strip mod semver prefix before mc version`() {
        assertEquals("0.4.10-1.20.1", com.phonelauncher.compat.scan.LooseVersion.normalizeModVersion("0.4.10-1.20.1"))
        assertEquals("2.0.0-1.7.10", com.phonelauncher.compat.scan.LooseVersion.normalizeModVersion("2.0.0-1.7.10"))
        assertEquals("1.2.3-1", com.phonelauncher.compat.scan.LooseVersion.normalizeModVersion("1.2.3-1"))
        assertEquals("0.5.3", com.phonelauncher.compat.scan.LooseVersion.normalizeModVersion("1.20.1-0.5.3"))
        assertEquals("0.5.3", com.phonelauncher.compat.scan.LooseVersion.normalizeModVersion("mc1.20.1-0.5.3"))
    }

    private companion object {
        val FORGE_TOML = """
            modLoader="javafml" # the loader
            loaderVersion="[52,)"
            license='MIT'
            [[mods]]
            modId="forgemod"
            version="${'$'}{file.jarVersion}"
            displayName="Forge Mod"
            description='''
            Multi-line
            text'''
            [[dependencies.forgemod]]
                modId="forge"
                mandatory=true
                versionRange="[52,)"
                ordering="NONE"
                side="BOTH"
            [[dependencies.forgemod]]
                modId="minecraft"
                mandatory=true
                versionRange="MC"
            [[dependencies.forgemod]]
                modId="serveronly"
                mandatory=true
                side="SERVER"
        """.trimIndent()
    }
}
