package com.phonelauncher.compat

import com.phonelauncher.compat.testing.ElfBytes
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Labeled mod profiles built the way real mods are laid out, each with whether it should be flagged (RISKY or
 * BROKEN) on the phone setup it is checked against. Guards the deep scan's precision and recall as a whole.
 */
class CompatAccuracyBenchmarkTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Profile(val name: String, val unsafe: Boolean, val ctx: CompatContext, val jar: () -> JarBuilder)

    private val gl = Fixtures.ctx()
    private val gl33 = Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3")
    private val vulkan = Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN)
    private val withVulkanMod = Fixtures.ctx(installed = listOf(Fixtures.installed("vulkanmod.jar", projectId = "JYQhtZtO")))
    private val forge = Fixtures.ctx(Fixtures.instance(Loader.FORGE))
    private val mc263 = Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "26.3"))

    private fun fabric(id: String = "mod", minecraft: String = "1.21.x", extra: String = "") =
        JarBuilder().fabric(id = id, minecraft = minecraft, extra = extra).clazz("com/example/$id/ModInit", classRefs = listOf("net/fabricmc/api/ModInitializer"))

    private fun mixinMod(id: String, vararg mixins: Pair<String, List<String>>, targets: Boolean = false, strings: List<String> = emptyList()): JarBuilder {
        val names = mixins.joinToString(",") { "\"${it.first}\"" }
        val jar = JarBuilder()
            .text("fabric.mod.json", """{"schemaVersion":1,"id":"$id","version":"1.0","depends":{"minecraft":"1.21.x"},"mixins":["$id.mixins.json"]}""")
            .text("$id.mixins.json", """{"package":"com.example.$id.mixin","client":[$names]}""")
        for ((name, into) in mixins) {
            val path = "com/example/$id/mixin/$name"
            jar.clazz(path, strings = strings, mixinClasses = if (targets) emptyList() else into, mixinTargets = if (targets) into.map { it.replace('/', '.') } else emptyList())
        }
        return jar
    }

    private fun forgeToml(mc: String) = """
        modLoader="javafml"
        loaderVersion="[52,)"
        license="MIT"
        [[mods]]
        modId="forgemod"
        version="1.0"
        [[dependencies.forgemod]]
            modId="minecraft"
            mandatory=true
            versionRange="$mc"
    """.trimIndent()

    private val profiles = listOf(
        Profile("plain content mod", false, gl) { fabric() },
        Profile("arm64 and x64 builds of one native", false, gl) {
            fabric().file("natives/arm64/libnoise.so", ElfBytes.of(ElfBytes.AARCH64)).file("natives/x64/libnoise.so", ElfBytes.of(ElfBytes.X86_64))
        },
        Profile("awt colours and images", false, gl) {
            fabric().clazz("com/example/mod/Tint", classRefs = listOf("java/awt/Color", "java/awt/image/BufferedImage", "java/awt/geom/Point2D"))
        },
        Profile("desktop launcher warning behind Main-Class", false, gl) {
            fabric()
                .text("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: com.example.mod.desktop.Warn\r\n\r\n")
                .clazz("com/example/mod/desktop/Warn", classRefs = listOf("javax/swing/JOptionPane"))
        },
        Profile("gl 4.5 behind GLCapabilities", false, gl33) {
            fabric().clazz("com/example/mod/Draw", classRefs = listOf("org/lwjgl/opengl/GL45", "org/lwjgl/opengl/GLCapabilities"))
        },
        Profile("gl 4.5 with a 4.6 renderer", false, gl) {
            fabric().clazz("com/example/mod/Draw", classRefs = listOf("org/lwjgl/opengl/GL45"))
        },
        Profile("Desktop behind a headless check", false, gl) {
            fabric().clazz("com/example/mod/Links", classRefs = listOf("java/awt/Desktop", "java/awt/GraphicsEnvironment"))
        },
        Profile("Desktop behind isDesktopSupported", false, gl) {
            fabric().clazz("com/example/mod/Links", classRefs = listOf("java/awt/Desktop"), strings = listOf("isDesktopSupported"))
        },
        Profile("shaded commons with awt", false, gl) {
            fabric().clazz("org/apache/commons/imaging/Gui", classRefs = listOf("java/awt/Frame"))
        },
        Profile("sdl3 gamepad on 26.3", false, mc263) {
            fabric(minecraft = ">=1.21").clazz("com/example/mod/Pad", classRefs = listOf("org/lwjgl/sdl/SDLGamepad"))
        },
        Profile("netty fallback natives", false, gl) {
            fabric()
                .file("META-INF/native/libnetty_transport_native_epoll_x86_64.so", ElfBytes.of(ElfBytes.X86_64))
                .file("META-INF/native/jansi-x64.dll", "MZ".toByteArray())
        },
        Profile("natives for every OS including android", false, gl) {
            fabric()
                .file("natives/libfoo-android-arm64-v8a.so", ElfBytes.of(ElfBytes.AARCH64))
                .file("natives/foo-windows-x64.dll", "MZ".toByteArray())
                .file("natives/libfoo-macos-universal.dylib", byteArrayOf(1))
        },
        Profile("WGL behind a platform check", false, gl) {
            fabric().clazz("com/example/mod/WinGl", classRefs = listOf("org/lwjgl/opengl/WGL", "org/lwjgl/system/Platform"))
        },
        Profile("hud mixin drawing with RenderSystem on vulkan", false, vulkan) {
            mixinMod("hudinfo", "InGameHudMixin" to listOf("net/minecraft/class_329"), strings = listOf("com/mojang/blaze3d/systems/RenderSystem", "net/minecraft/class_757"))
        },
        Profile("mojang-named gui mixin on vulkan", false, vulkan) {
            mixinMod("guitweaks", "GuiMixin" to listOf("net/minecraft/client/gui/Gui"), targets = true, strings = listOf("net/minecraft/client/renderer/GameRenderer"))
        },
        Profile("entity renderer mixin on vulkan", false, vulkan) {
            mixinMod("mobfaces", "LivingRendererMixin" to listOf("net/minecraft/class_922"))
        },
        Profile("server tick mixins on vulkan", false, vulkan) {
            mixinMod("tickfix", "ServerWorldMixin" to listOf("net/minecraft/class_3218"), "ChunkMixin" to listOf("net/minecraft/class_2818"))
        },
        Profile("render mixins on opengl are info only", false, gl) {
            mixinMod("fastrender", "WorldRendererMixin" to listOf("net/minecraft/class_761"), "GameRendererMixin" to listOf("net/minecraft/class_757"))
        },
        Profile("vulkanmod's own render mixins", false, vulkan) {
            mixinMod("vulkanmod", "RenderSystemMixin" to listOf("com/mojang/blaze3d/systems/RenderSystem"))
        },
        Profile("mixin in a render-named package with a harmless target", false, vulkan) {
            JarBuilder()
                .text("fabric.mod.json", """{"id":"t","version":"1","depends":{"minecraft":"1.21.x"},"mixins":["t.mixins.json"]}""")
                .text("t.mixins.json", """{"package":"net.minecraft.client.render.mixin","mixins":["Harmless"]}""")
                .clazz("net/minecraft/client/render/mixin/Harmless", mixinClasses = listOf("net/minecraft/class_1937"))
        },
        Profile("java 21 classes on java 21", false, gl) { fabric().clazz("com/example/mod/Records", major = 65) },
        Profile("clean nested library", false, gl) {
            fabric().nested("META-INF/jars/lib.jar", JarBuilder().clazz("lib/Util", major = 61))
        },
        Profile("forge mod on forge", false, forge) {
            JarBuilder().text("META-INF/mods.toml", forgeToml("[1.21.1,1.22)")).clazz("org/ex/ForgeMod")
        },

        Profile("x86-only native", true, gl) { fabric().file("natives/libfoo.so", ElfBytes.of(ElfBytes.X86_64)) },
        Profile("windows and mac natives only", true, gl) {
            fabric().file("foo.dll", "MZ".toByteArray()).file("libfoo.dylib", byteArrayOf(1))
        },
        Profile("arm32-only native on a 64-bit phone", true, gl) { fabric().file("libfoo.so", ElfBytes.of(ElfBytes.ARM)) },
        Profile("desktop glibc aarch64 native", true, gl) {
            fabric().file("natives/libdesktop.so", ElfBytes.of(ElfBytes.AARCH64) + "ld-linux-aarch64.so.1\u0000libc.so.6\u0000".toByteArray())
        },
        Profile("gl 4.5 on a 3.3 renderer", true, gl33) {
            fabric().clazz("com/example/mod/Draw", classRefs = listOf("org/lwjgl/opengl/GL45"))
        },
        Profile("direct opengl on vulkan", true, vulkan) {
            fabric().clazz("com/example/mod/Draw", classRefs = listOf("org/lwjgl/opengl/GL11"))
        },
        Profile("direct opengl next to vulkanmod", true, withVulkanMod) {
            fabric().clazz("com/example/mod/Draw", classRefs = listOf("org/lwjgl/opengl/GL20"))
        },
        Profile("awt window", true, gl) { fabric().clazz("com/example/mod/Ui", classRefs = listOf("java/awt/Frame")) },
        Profile("swing dialog in game code", true, gl) {
            fabric().clazz("com/example/mod/Ask", classRefs = listOf("javax/swing/JOptionPane"))
        },
        Profile("system tray", true, gl) { fabric().clazz("com/example/mod/Tray", classRefs = listOf("java/awt/SystemTray")) },
        Profile("jinput controllers", true, gl) {
            fabric().clazz("com/example/mod/Pad", classRefs = listOf("net/java/games/input/Controller"))
        },
        Profile("sdl3 gamepad before 26.3", true, gl) {
            fabric(minecraft = ">=1.21").clazz("com/example/mod/Pad", classRefs = listOf("org/lwjgl/sdl/SDLGamepad"))
        },
        Profile("embedded chromium", true, gl) { fabric().clazz("com/example/mod/Browser", classRefs = listOf("org/cef/CefApp")) },
        Profile("foreign function api", true, gl) { fabric().clazz("com/example/mod/Native", classRefs = listOf("java/lang/foreign/Arena")) },
        Profile("unguarded WGL", true, gl) { fabric().clazz("com/example/mod/WinGl", classRefs = listOf("org/lwjgl/opengl/WGL")) },
        Profile("java 25 classes on java 21", true, gl) { fabric().clazz("com/example/mod/New", major = 69) },
        Profile("declares java 25", true, gl) {
            JarBuilder().text("fabric.mod.json", """{"id":"t","version":"1","depends":{"java":">=25"}}""").clazz("t/A")
        },
        Profile("wrong minecraft version", true, gl) { fabric(minecraft = "1.20.x") },
        Profile("missing required mod", true, gl) { fabric(extra = ""","sodium":">=0.5"""") },
        Profile("forge mod on fabric", true, gl) {
            JarBuilder().text("META-INF/mods.toml", forgeToml("[1.21.1,1.22)")).clazz("org/ex/ForgeMod")
        },
        Profile("intermediary world renderer mixin on vulkan", true, vulkan) {
            mixinMod("fastsky", "WorldRendererMixin" to listOf("net/minecraft/class_761"))
        },
        Profile("intermediary game renderer mixin next to vulkanmod", true, withVulkanMod) {
            mixinMod("zoom", "GameRendererMixin" to listOf("net/minecraft/class_757"))
        },
        Profile("intermediary chunk builder target string on vulkan", true, vulkan) {
            mixinMod("chunks", "BuiltChunkMixin" to listOf("net/minecraft/class_846\$class_851"), targets = true)
        },
        Profile("mojang level renderer mixin on vulkan", true, vulkan) {
            mixinMod("outlines", "LevelRendererMixin" to listOf("net/minecraft/client/renderer/LevelRenderer"), targets = true)
        },
        Profile("blaze3d mixin on vulkan", true, vulkan) {
            mixinMod("shaders", "RenderSystemMixin" to listOf("com/mojang/blaze3d/systems/RenderSystem"), "HudMixin" to listOf("net/minecraft/class_329"))
        },
    )

    @Test fun `deep scan is at least 95 percent precise and complete on labeled profiles`() {
        assertTrue("need at least 40 profiles, have ${profiles.size}", profiles.size >= 40)
        val wrong = mutableListOf<String>()
        var tp = 0
        var fp = 0
        var fn = 0
        var tn = 0
        for (p in profiles) {
            val v = runBlocking { Fixtures.checker(tmp.newFolder()).deep(p.jar().writeTo(tmp.newFile()), p.ctx) }
            val flagged = v.level == Level.RISKY || v.level == Level.BROKEN
            when {
                flagged && p.unsafe -> tp++
                flagged -> { fp++; wrong += "false alarm: ${p.name} ${v.reasons.map { it.code }}" }
                p.unsafe -> { fn++; wrong += "missed: ${p.name} ${v.level} ${v.reasons.map { it.code }}" }
                else -> tn++
            }
        }
        val precision = tp.toDouble() / (tp + fp).coerceAtLeast(1)
        val recall = tp.toDouble() / (tp + fn).coerceAtLeast(1)
        val falseAlarms = fp.toDouble() / (fp + tn).coerceAtLeast(1)
        val report = "precision $precision, recall $recall, false alarms $falseAlarms\n" + wrong.joinToString("\n")
        assertTrue(report, precision >= 0.95)
        assertTrue(report, recall >= 0.95)
        assertTrue(report, falseAlarms <= 0.05)
    }
}
