package com.phonelauncher.autosetup

import com.phonelauncher.core.model.GraphicsApi.OPENGL
import com.phonelauncher.core.model.GraphicsApi.VULKAN
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.WeeklySnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSetupOverridesAndCatalogTest {
    private val full = Fixtures.autoSetup()
    private val engine = Fixtures.autoSetup(Fixtures.engineCatalog)

    private fun ids(configs: List<LaunchConfig>) = configs.map { it.renderer.id }
    private fun codes(config: LaunchConfig) = config.reasons.map { it.code }
    private fun pairs(configs: List<LaunchConfig>) = configs.map { it.renderer.id to it.graphicsApi }

    @Test
    fun userVulkanKeepsNativeFirstEvenWhenThePhoneLooksUnable() = runTest {
        val configs = full.fallbackChain(Fixtures.adrenoNoDynamicRendering, Fixtures.instance("26.2", settings = InstanceSettings(graphicsApiOverride = VULKAN)))
        assertEquals(
            listOf("native_vulkan" to VULKAN, "mobileglues" to OPENGL, "zink" to OPENGL),
            pairs(configs),
        )
        val first = configs.first()
        val warning = first.reasons.first()
        assertEquals("renderer_user_vulkan_unsupported", warning.code)
        assertTrue(warning.fallbackText.contains("may crash"))
        assertTrue("api_user_choice" in codes(first))
        configs.drop(1).forEach {
            assertFalse("api_user_choice" in codes(it))
            assertTrue("api_opengl_forced" in codes(it))
        }
    }

    @Test
    fun userVulkanOnAnAblePhone() = runTest {
        val configs = full.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.2", settings = InstanceSettings(graphicsApiOverride = VULKAN)))
        assertEquals("native_vulkan" to VULKAN, pairs(configs).first())
        assertEquals(listOf("renderer_native_vulkan", "api_user_choice"), codes(configs.first()).take(2))
        assertTrue(configs.drop(1).all { it.graphicsApi == OPENGL })
    }

    @Test
    fun userVulkanIsIgnoredWithoutMojangsVulkanBackend() = runTest {
        val vulkan = full.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(graphicsApiOverride = VULKAN)))
        val auto = full.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1"))
        assertEquals(ids(auto), ids(vulkan))
        assertTrue(vulkan.all { it.graphicsApi == OPENGL })
        vulkan.forEach { config ->
            val reason = config.reasons.single { it.code.startsWith("api_") }
            assertEquals("api_vulkan_ignored", reason.code)
            assertEquals("Minecraft 1.20.1 can't draw with Vulkan, so it uses OpenGL.", reason.fallbackText)
        }
    }

    @Test
    fun userOpenGlDropsNativeVulkanAndNeverPairsGlRenderersWithVulkan() = runTest {
        val configs = full.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.2", settings = InstanceSettings(graphicsApiOverride = OPENGL)))
        assertEquals(listOf("mobileglues" to OPENGL, "zink" to OPENGL), pairs(configs))
        assertTrue(configs.all { "api_user_choice" in codes(it) })
    }

    @Test
    fun heapOverrideIsClampedToTheSliderRange() = runTest {
        val low = full.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(heapMbOverride = 100)))
        assertEquals(512, low.heapMb)
        assertEquals(mapOf("asked" to "100", "heap" to "512", "min" to "512", "max" to "8064"), low.reasons.single { it.code == "heap_clamped" }.args)

        val high = full.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(heapMbOverride = 20000)))
        assertEquals(8064, high.heapMb)
        assertTrue("heap_clamped" in codes(high))
        assertTrue(high.jvmArgs.contains("-Xmx8064m"))

        val fine = full.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(heapMbOverride = 4096)))
        assertEquals(4096, fine.heapMb)
        assertFalse("heap_clamped" in codes(fine))
    }

    @Test
    fun oldVersionsGetKryptonFirstAndTheWhyNamesIt() = runTest {
        val expected = mapOf(
            Fixtures.adrenoDynamicRendering to listOf("gl4es", "mobileglues", "zink"),
            Fixtures.adrenoNoDynamicRendering to listOf("gl4es", "mobileglues", "zink"),
            Fixtures.mali to listOf("gl4es", "mobileglues", "zink"),
            Fixtures.arm32 to listOf("gl4es", "mobileglues"),
            Fixtures.threeGb to listOf("gl4es", "zink", "mobileglues"),
        )
        expected.forEach { (device, chain) ->
            listOf("1.7.10", "1.12.2", "1.16.5").forEach { version ->
                val configs = engine.fallbackChain(device, Fixtures.instance(version))
                assertEquals("${device.model} $version", chain, ids(configs))
                val first = configs.first()
                assertEquals("renderer_best_match", first.reasons.first().code)
                assertEquals("Krypton Wrapper", first.reasons.first().args["renderer"])
                assertTrue(first.reasons.none { it.code == "renderer_not_shipped" })
            }
        }
    }

    @Test
    fun oldIdsThatAreNotNumbersStillGetGl4es() = runTest {
        listOf("b1.7.3", "a1.2.6", "rd-132211", "c0.30_01c", "19w14a").forEach { v ->
            assertEquals(v, "gl4es", engine.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance(v)).renderer.id)
        }
        assertEquals("mobileglues", engine.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("24w14a")).renderer.id)
    }

    @Test
    fun modernWeeklySnapshotChainsNeverReachGl4es() = runTest {
        listOf("20w45a", "24w14a", "25w31a", "24w14potato").forEach { v ->
            val gl4es = Fixtures.instance(v, settings = InstanceSettings(rendererOverride = RendererId.GL4ES))
            val chain = engine.fallbackChain(Fixtures.adrenoDynamicRendering, gl4es).map { it.renderer.id }
            assertFalse("$v: $chain", "gl4es" in chain)
            assertEquals(v, "mobileglues", chain.first())
        }
    }

    @Test
    fun theRulesAndTheEngineAgreeWhere1_17Starts() {
        assertEquals(WeeklySnapshot.FIRST_1_17, Fixtures.rules.eras.single { it.id == "modern" }.weeklySnapshotSince?.let(WeeklySnapshot::parseOrNull))
    }

    @Test
    fun engineCatalogNeverReturnsUnshippedRenderers() = runTest {
        val shipped = Fixtures.engineCatalog.renderers()
        listOf(Fixtures.adrenoDynamicRendering, Fixtures.adrenoNoDynamicRendering, Fixtures.mali, Fixtures.arm32, Fixtures.threeGb).forEach { device ->
            val odd = listOf("b1.7.3", "rd-132211", "19w14a", "24w14a", "26w05a", "26.2-snapshot-1", "26.4-snapshot-10")
            (listOf("1.12.2", "1.16.5", "1.17", "1.20.1", "1.21.4", "26.1", "26.2") + odd).forEach { version ->
                val configs = engine.fallbackChain(device, Fixtures.instance(version))
                configs.forEach { config ->
                    assertTrue("${device.model} $version: ${ids(configs)}", shipped.any { it.id == config.renderer && it.minecraft.admits(version) })
                }
                assertTrue(configs.isNotEmpty())
            }
        }
        assertEquals(listOf("native_vulkan", "mobileglues", "zink"), ids(engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.2"))))
        assertEquals(listOf("zink", "mobileglues"), ids(engine.fallbackChain(Fixtures.threeGb, Fixtures.instance("1.20.1"))))
        assertEquals(listOf("mobileglues", "zink"), ids(engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26w05a"))))
        assertEquals(listOf("mobileglues", "zink"), ids(engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.2-snapshot-1"))))
        assertEquals("native_vulkan", ids(engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.4-snapshot-10"))).first())
    }

    @Test
    fun kryptonPickedForANewVersionIsReplaced() = runTest {
        val configs = engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(rendererOverride = RendererId.GL4ES)))
        assertEquals(listOf("mobileglues", "zink"), ids(configs))
        assertTrue("renderer_user_choice_wrong_version" in codes(configs.first()))
    }

    @Test
    fun userRendererThatDoesNotShipIsReplaced() = runTest {
        val configs = engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(rendererOverride = RendererId.LTW)))
        assertEquals(listOf("mobileglues", "zink"), ids(configs))
        assertTrue("renderer_user_choice_unavailable" in codes(configs.first()))
    }

    @Test
    fun userRendererOnlyTheCatalogKnowsIsAllowed() = runTest {
        val withAngle = Fixtures.autoSetup(Fixtures.catalog("mobileglues", "zink", "native_vulkan", "angle"))
        val configs = withAngle.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1", settings = InstanceSettings(rendererOverride = RendererId.ANGLE)))
        assertEquals(listOf("angle", "mobileglues", "zink"), ids(configs))
        assertEquals(OPENGL, configs.first().graphicsApi)
        assertEquals("renderer_user_choice", configs.first().reasons.first().code)
    }

    @Test
    fun fallsToTheNextShippedRendererInRuleOrder() = runTest {
        val zinkOnly = Fixtures.autoSetup(Fixtures.catalog("zink"))
        assertEquals(listOf("zink"), ids(zinkOnly.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.12.2"))))
        val noVulkan = Fixtures.autoSetup(Fixtures.catalog("mobileglues", "zink"))
        assertEquals(listOf("mobileglues", "zink"), ids(noVulkan.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("26.2"))))
    }

    @Test
    fun failsClearlyWhenNothingShips() = runTest {
        val empty = Fixtures.autoSetup(Fixtures.catalog())
        val e = assertThrows(NoShippedRendererException::class.java) {
            kotlinx.coroutines.runBlocking { empty.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.20.1")) }
        }
        assertTrue(e.message!!.contains("1.20.1"))
        val vulkanOnly = Fixtures.autoSetup(Fixtures.catalog("native_vulkan"))
        assertThrows(NoShippedRendererException::class.java) {
            kotlinx.coroutines.runBlocking { vulkanOnly.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.12.2")) }
        }
    }
}
