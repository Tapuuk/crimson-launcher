package com.phonelauncher.engine

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.ReservedEnv
import com.phonelauncher.engine.launch.GraphicsApiMapping
import com.phonelauncher.engine.launch.OptionsTxt
import com.phonelauncher.engine.renderer.RendererCatalogParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private fun asset(path: String): String {
    var dir: File? = File("").absoluteFile
    while (dir != null && !File(dir, "src/main/assets").isDirectory) dir = dir.parentFile
    val f = File(dir ?: File("engine"), "src/main/assets/$path").takeIf { it.isFile } ?: File("engine/src/main/assets/$path")
    return f.readText()
}

class RendererCatalogTest {
    @Test
    fun aPlayerCantOverrideTheMesaOrMobileGluesVariablesABundledRendererSets() {
        val names = Abi.entries.flatMap { RendererCatalogParser.parse(asset(RendererCatalogParser.ASSET), it) }.flatMap { it.env.keys }
        val owned = names.filter { it.startsWith("MESA_") || it.startsWith("MG_") }
        assertTrue(owned.isNotEmpty())
        for (name in owned) assertTrue(name, ReservedEnv.contains(name))
    }

    private val known = setOf(
        RendererId.GL4ES, RendererId.MOBILEGLUES, RendererId.ZINK, RendererId.ANGLE, RendererId.LTW, RendererId.NATIVE_VULKAN,
    )

    @Test
    fun theShippedFileListsExactlyWhatThisBuildPackages() {
        val all = RendererCatalogParser.parse(asset(RendererCatalogParser.ASSET), Abi.ARM64_V8A)
        assertEquals(listOf(RendererId.MOBILEGLUES, RendererId.ZINK, RendererId.GL4ES, RendererId.NATIVE_VULKAN), all.map { it.id })
        assertTrue(all.all { it.id in known })
        assertTrue("LTW and ANGLE are not shipped as renderers", all.none { it.id in setOf(RendererId.LTW, RendererId.ANGLE) })
        assertTrue("nothing is verified yet", all.none { it.capability.verified })
        val vulkan = all.single { it.id == RendererId.NATIVE_VULKAN }
        assertEquals(GraphicsApi.VULKAN, vulkan.graphicsApi)
        assertTrue(vulkan.capability.needsVulkan)
        assertFalse(vulkan.capability.minecraft.contains("1.21.4"))
        assertTrue(vulkan.capability.minecraft.contains("26.2"))
        val zink = all.single { it.id == RendererId.ZINK }
        assertEquals("libEGL_mesa.so", zink.eglLibrary)
        assertFalse(zink.useSfpew)
        // SDL games load Mesa's EGL themselves and never run the bridge's GL setup, which is where these were set.
        assertEquals("zink", zink.env["GALLIUM_DRIVER"])
        assertEquals("zink", zink.env["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("1", zink.env["MESA_ANDROID_NO_KMS_SWRAST"])
        val krypton = all.single { it.id == RendererId.GL4ES }
        assertEquals("libng_gl4es.so", krypton.glLibrary)
        assertTrue(krypton.capability.minecraft.contains("1.7.10"))
        assertTrue(krypton.capability.minecraft.contains("1.16.5"))
        assertFalse(krypton.capability.minecraft.contains("1.17"))
        assertEquals(2, RendererCatalogParser.parse(asset(RendererCatalogParser.ASSET), Abi.ARMEABI_V7A).count { it.id in setOf(RendererId.GL4ES, RendererId.MOBILEGLUES) })
    }

    @Test
    fun oldIdsThatAreNotReleaseNumbersCanLaunchOnGl4esButNotOnTheVulkanBackend() {
        val all = RendererCatalogParser.parse(asset(RendererCatalogParser.ASSET), Abi.ARM64_V8A).associateBy { it.id }
        listOf("b1.7.3", "a1.2.6", "rd-132211", "c0.30_01c", "19w14a").forEach { v ->
            assertTrue(v, all.getValue(RendererId.GL4ES).runs(v))
            assertFalse(v, all.getValue(RendererId.NATIVE_VULKAN).runs(v))
        }
        assertFalse(all.getValue(RendererId.GL4ES).runs("1.17"))
        assertTrue(all.getValue(RendererId.NATIVE_VULKAN).runs("26.2"))
    }

    @Test
    fun weeklySnapshotsFrom1_17OnAreRefusedByGl4es() {
        val all = RendererCatalogParser.parse(asset(RendererCatalogParser.ASSET), Abi.ARM64_V8A).associateBy { it.id }
        listOf("20w45a", "24w14a", "25w31a", "24w14potato").forEach { v ->
            assertFalse(v, all.getValue(RendererId.GL4ES).runs(v))
            assertTrue(v, all.getValue(RendererId.MOBILEGLUES).runs(v))
            assertFalse(v, all.getValue(RendererId.NATIVE_VULKAN).runs(v))
        }
        assertTrue(all.getValue(RendererId.GL4ES).runs("20w30a"))
    }

    @Test
    fun filtersByAbi() {
        val text = """
            {"schemaVersion":1,"renderers":[
              {"capability":{"id":"mobileglues","displayName":"MG","needsVulkan":false,"abis":["ARM64_V8A"]},
               "engineId":"e","graphicsApi":"OPENGL","glLibrary":"a.so","eglLibrary":"a.so"},
              {"capability":{"id":"zink","displayName":"Z","needsVulkan":true,"abis":["ARM64_V8A","X86_64"]},
               "engineId":"z","graphicsApi":"OPENGL","glLibrary":"b.so","eglLibrary":"b.so","future":1}
            ]}
        """.trimIndent()
        assertEquals(listOf(RendererId.ZINK), RendererCatalogParser.parse(text, Abi.X86_64).map { it.id })
        assertEquals(2, RendererCatalogParser.parse(text, Abi.ARM64_V8A).size)
        assertTrue(RendererCatalogParser.parse(text, Abi.X86).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesAnUnknownSchema() {
        RendererCatalogParser.parse("""{"schemaVersion":2,"renderers":[]}""", Abi.ARM64_V8A)
    }
}

class OptionsTxtTest {
    @Test
    fun replacesInPlaceKeepsOtherLinesAndAppendsNewKeys() {
        val before = "version:3955\nfullscreen:true\nlang:de_de\nweird line\noverrideWidth:0\n"
        val after = OptionsTxt.rewrite(before, linkedMapOf("fullscreen" to "false", "overrideWidth" to "1920", "preferredGraphicsBackend" to "\"vulkan\""))
        assertEquals("version:3955\nfullscreen:false\nlang:de_de\nweird line\noverrideWidth:1920\npreferredGraphicsBackend:\"vulkan\"\n", after)
    }

    @Test
    fun writesAFreshFile() {
        assertEquals("a:1\nb:2\n", OptionsTxt.rewrite(null, linkedMapOf("a" to "1", "b" to "2")))
    }

    @Test
    fun theFirstLaunchStartsFromTheModpacksDefaultsSoYosbrStillAppliesThem() {
        val game = kotlin.io.path.createTempDirectory("options").toFile()
        try {
            File(game, "config/yosbr").mkdirs()
            File(game, "config/yosbr/options.txt").writeText("guiScale:3\nresourcePacks:[\"vanilla\",\"file/A.zip\"]\n")
            OptionsTxt.write(game, mapOf("overrideWidth" to "1920"))
            assertEquals("guiScale:3\nresourcePacks:[\"vanilla\",\"file/A.zip\"]\noverrideWidth:1920\n", File(game, "options.txt").readText())

            File(game, "options.txt").writeText("guiScale:2\n")
            OptionsTxt.write(game, mapOf("overrideWidth" to "1280"))
            assertEquals("the game's own file wins once it has one", "guiScale:2\noverrideWidth:1280\n", File(game, "options.txt").readText())

            File(game, "options.txt").delete()
            File(game, "config/yosbr").deleteRecursively()
            File(game, "config/modpack_defaults").mkdirs()
            File(game, "config/modpack_defaults/options.txt").writeText("guiScale:4\n")
            OptionsTxt.write(game, mapOf("overrideWidth" to "1920"))
            assertEquals("Config Manager's defaults count too", "guiScale:4\noverrideWidth:1920\n", File(game, "options.txt").readText())
        } finally {
            game.deleteRecursively()
        }
    }

    @Test
    fun writingSwapsInANewFileSoAKillMidWriteCannotEmptyTheOldOne() {
        val game = kotlin.io.path.createTempDirectory("options").toFile()
        try {
            val options = File(game, "options.txt").apply { writeText("guiScale:2\n") }
            val old = File(game, "old.txt")
            java.nio.file.Files.createLink(old.toPath(), options.toPath())
            OptionsTxt.write(game, mapOf("overrideWidth" to "1920"))
            assertEquals("guiScale:2\noverrideWidth:1920\n", options.readText())
            assertEquals("the old file is never written in place", "guiScale:2\n", old.readText())
            assertFalse(File(game, "options.txt.tmp").exists())
        } finally {
            game.deleteRecursively()
        }
    }

    @Test
    fun keepsValuesThatContainColons() {
        assertEquals("key:new\nlastServer:mc.example.org:25565\n", OptionsTxt.rewrite("key:old\nlastServer:mc.example.org:25565", mapOf("key" to "new")))
    }

    @Test
    fun openGlIsPinnedOnEveryGraphicsApiVersion() {
        val m = GraphicsApiMapping.parse(asset(GraphicsApiMapping.ASSET))
        for (v in listOf("26.2", "26.3", "26.4", "27.1")) {
            assertEquals("preferredGraphicsBackend" to "\"opengl\"", m.entryFor(GraphicsApi.OPENGL, v))
            assertEquals(listOf("--graphicsBackend", "opengl"), m.argsFor(GraphicsApi.OPENGL, v))
        }
        assertNull(m.entryFor(GraphicsApi.OPENGL, "26.1"))
        assertEquals(emptyList<String>(), m.argsFor(GraphicsApi.OPENGL, "26.1"))
    }

    @Test
    fun graphicsApiMappingComesFromTheAsset() {
        val m = GraphicsApiMapping.parse(asset(GraphicsApiMapping.ASSET))
        assertEquals("preferredGraphicsBackend" to "\"opengl\"", m.entryFor(GraphicsApi.OPENGL, "26.2"))
        assertEquals("preferredGraphicsBackend" to "\"vulkan\"", m.entryFor(GraphicsApi.VULKAN, "26.3"))
        assertNull("older versions have no such option", m.entryFor(GraphicsApi.VULKAN, "1.21.4"))
        assertEquals(listOf("--graphicsBackend", "vulkan"), m.argsFor(GraphicsApi.VULKAN, "26.2"))
        assertEquals(emptyList<String>(), m.argsFor(GraphicsApi.OPENGL, "1.21.4"))
    }
}
