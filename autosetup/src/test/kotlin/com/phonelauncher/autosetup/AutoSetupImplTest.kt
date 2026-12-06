package com.phonelauncher.autosetup

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.GraphicsApi.OPENGL
import com.phonelauncher.core.model.GraphicsApi.VULKAN
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.VulkanInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSetupImplTest {
    private val autoSetup = Fixtures.autoSetup()

    private val versions = listOf("1.12.2", "1.16.5", "1.20.1", "1.21.4", "26.2")
    private val shipped = setOf("native_vulkan", "mobileglues", "zink", "gl4es")

    private suspend fun chain(device: DeviceProfile, version: String, history: List<LaunchOutcome> = emptyList(), settings: InstanceSettings = InstanceSettings()) =
        autoSetup.fallbackChain(device, Fixtures.instance(version, settings = settings), history).also(::assertApisMatchRenderers)

    private fun assertApisMatchRenderers(configs: List<LaunchConfig>) = configs.forEach {
        assertEquals("${it.renderer} with ${it.graphicsApi}", it.renderer == RendererId.NATIVE_VULKAN, it.graphicsApi == VULKAN)
    }

    private fun ids(configs: List<LaunchConfig>) = configs.map { it.renderer.id }

    private fun codes(config: LaunchConfig) = config.reasons.map { it.code }

    private suspend fun expectMatrix(device: DeviceProfile, expected: Map<String, List<String>>, firstApi26: GraphicsApi) {
        versions.forEach { v ->
            val configs = chain(device, v)
            assertEquals("${device.model} on $v", expected.getValue(v), ids(configs))
            assertEquals(configs.first(), autoSetup.recommend(device, Fixtures.instance(v)))
            assertTrue("${device.model} on $v reaches a shipped renderer", ids(configs).any { it in shipped })
        }
        assertEquals(firstApi26, chain(device, "26.2").first().graphicsApi)
        versions.filter { it != "26.2" }.forEach { v -> assertTrue(chain(device, v).all { it.graphicsApi == OPENGL }) }
    }

    @Test
    fun adrenoWithDynamicRendering() = runTest {
        val old = listOf("gl4es", "mobileglues", "zink")
        val modern = listOf("mobileglues", "zink")
        expectMatrix(
            Fixtures.adrenoDynamicRendering,
            mapOf("1.12.2" to old, "1.16.5" to old, "1.20.1" to modern, "1.21.4" to modern, "26.2" to listOf("native_vulkan", "mobileglues", "zink")),
            VULKAN,
        )
        val first = chain(Fixtures.adrenoDynamicRendering, "26.2").first()
        assertEquals(listOf("renderer_native_vulkan", "api_vulkan"), codes(first).take(2))
        assertEquals("Your phone supports Vulkan 1.3 with the features Minecraft needs.", first.reasons.first().fallbackText)
        val backup = chain(Fixtures.adrenoDynamicRendering, "26.2")[1]
        assertEquals(OPENGL, backup.graphicsApi)
        assertTrue("api_opengl_forced" in codes(backup))
        assertEquals(3840, first.heapMb)
    }

    @Test
    fun adrenoWithoutDynamicRenderingFallsBackToMobileGlues() = runTest {
        val old = listOf("gl4es", "mobileglues", "zink")
        val modern = listOf("mobileglues", "zink")
        expectMatrix(
            Fixtures.adrenoNoDynamicRendering,
            mapOf("1.12.2" to old, "1.16.5" to old, "1.20.1" to modern, "1.21.4" to modern, "26.2" to modern),
            OPENGL,
        )
        val configs = chain(Fixtures.adrenoNoDynamicRendering, "26.2")
        assertTrue(configs.all { it.graphicsApi == OPENGL })
        val first = configs.first()
        assertEquals(RendererId.MOBILEGLUES, first.renderer)
        assertTrue("renderer_not_supported" in codes(first))
        val crash = first.reasons.single { it.code == "api_opengl_vulkan_unsupported" }
        assertTrue(crash.fallbackText.contains("crash on start"))
        assertTrue(crash.fallbackText.contains("VK_KHR_dynamic_rendering"))
    }

    @Test
    fun nativeVulkanNeedsEachExtension26Point2ChecksByNameEvenOnVulkan14() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        listOf("VK_KHR_dynamic_rendering", "VK_KHR_synchronization2", "VK_EXT_vertex_attribute_divisor", "VK_KHR_push_descriptor", "VK_KHR_swapchain").forEach { ext ->
            val missing = full.copy(vulkan = vk.copy(apiMinor = 4, extensions = vk.extensions - ext))
            val configs = chain(missing, "26.2")
            assertEquals(ext, listOf(RendererId.MOBILEGLUES, RendererId.ZINK), configs.map { it.renderer })
            assertTrue(ext, configs.first().reasons.single { it.code == "api_opengl_vulkan_unsupported" }.fallbackText.contains(ext))
        }
    }

    private val minecraftFeatures = listOf(
        "multiDrawIndirect", "drawIndirectFirstInstance", "samplerAnisotropy", "shaderDrawParameters", "timelineSemaphore",
        "hostQueryReset", "synchronization2", "dynamicRendering", "vertexAttributeInstanceRateDivisor",
    )

    @Test
    fun nativeVulkanNeedsEachFeature26Point3Requires() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val allFeatures = full.copy(vulkan = vk.copy(features = minecraftFeatures))
        assertEquals(RendererId.NATIVE_VULKAN, chain(allFeatures, "26.3").first().renderer)
        minecraftFeatures.forEach { feature ->
            val missing = full.copy(vulkan = vk.copy(features = minecraftFeatures - feature))
            val configs = chain(missing, "26.3")
            assertEquals(feature, listOf(RendererId.MOBILEGLUES, RendererId.ZINK), configs.map { it.renderer })
            assertTrue(feature, configs.first().reasons.single { it.code == "api_opengl_vulkan_unsupported" }.fallbackText.contains(feature))
        }
    }

    @Test
    fun nativeVulkanStaysFirstWhenTheProbeSawOnlyTheVersionOrNoFeatures() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val versionOnly = full.copy(vulkan = vk.copy(extensions = emptyList(), features = null, detailed = false))
        assertEquals(RendererId.NATIVE_VULKAN, chain(versionOnly, "26.3").first().renderer)
        val unreadFeatures = full.copy(vulkan = vk.copy(features = null))
        assertEquals(RendererId.NATIVE_VULKAN, chain(unreadFeatures, "26.3").first().renderer)
    }

    @Test
    fun zinkIsNeverPickedOnEmulatedOrSoftwareVulkan() = runTest {
        val first = chain(Fixtures.emulator, "1.21.1")
        assertEquals(listOf(RendererId.MOBILEGLUES), first.map { it.renderer })
        assertEquals(listOf(RendererId.GL4ES, RendererId.MOBILEGLUES), chain(Fixtures.emulator, "1.12.2").map { it.renderer })
        val vk = Fixtures.emulator.vulkan!!
        val software = Fixtures.emulator.copy(vulkan = vk.copy(deviceName = "Some Vulkan Device", deviceType = VulkanInfo.DEVICE_TYPE_CPU))
        assertFalse(RendererId.ZINK in chain(software, "1.21.1").map { it.renderer })
        assertEquals(RendererId.ZINK, chain(Fixtures.adrenoNoDynamicRendering, "1.21.1")[1].renderer)
    }

    @Test
    fun theSkipReasonListsEveryMissingExtension() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val missing = full.copy(vulkan = vk.copy(extensions = vk.extensions - "VK_EXT_vertex_attribute_divisor" - "VK_KHR_push_descriptor"))
        val skipped = chain(missing, "26.3").first().reasons.single { it.code == "renderer_not_supported" }
        assertEquals("Vulkan (built into Minecraft) was skipped because it needs Vulkan features (VK_EXT_vertex_attribute_divisor and VK_KHR_push_descriptor).", skipped.fallbackText)
        assertEquals("Phone has Vulkan ${vk.apiMajor}.${vk.apiMinor} without VK_EXT_vertex_attribute_divisor and VK_KHR_push_descriptor", skipped.detail)
        val crash = chain(missing, "26.3").first().reasons.single { it.code == "api_opengl_vulkan_unsupported" }
        assertTrue(crash.fallbackText.contains("VK_EXT_vertex_attribute_divisor and VK_KHR_push_descriptor"))
    }

    @Test
    fun theSkipReasonListsMissingExtensionsAndFeaturesTogether() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val missing = full.copy(
            vulkan = vk.copy(
                extensions = vk.extensions - "VK_KHR_push_descriptor",
                features = minecraftFeatures - "timelineSemaphore" - "hostQueryReset",
            ),
        )
        val skipped = chain(missing, "26.3").first().reasons.single { it.code == "renderer_not_supported" }
        assertTrue(skipped.fallbackText.contains("(VK_KHR_push_descriptor, timelineSemaphore and hostQueryReset)"))
        assertTrue(skipped.detail!!.endsWith("without VK_KHR_push_descriptor, the timelineSemaphore feature and the hostQueryReset feature"))
    }

    @Test
    fun aSingleMissingItemKeepsItsShortWording() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val missing = full.copy(vulkan = vk.copy(extensions = vk.extensions - "VK_KHR_push_descriptor"))
        val skipped = chain(missing, "26.3").first().reasons.single { it.code == "renderer_not_supported" }
        assertEquals("Vulkan (built into Minecraft) was skipped because it needs a Vulkan feature (VK_KHR_push_descriptor).", skipped.fallbackText)
    }

    @Test
    fun noneSupportedFollowsTheChosenRenderersOwnGate() = runTest {
        val full = Fixtures.adrenoDynamicRendering
        val vk = full.vulkan!!
        val noNativeVulkan = full.copy(vulkan = vk.copy(extensions = vk.extensions - "VK_EXT_vertex_attribute_divisor" - "VK_KHR_push_descriptor"))
        val passes = chain(noNativeVulkan, "26.3").first()
        assertEquals(RendererId.MOBILEGLUES, passes.renderer)
        assertTrue("renderer_not_supported" in codes(passes))
        assertFalse("renderer_none_supported" in codes(passes))
        assertEquals("renderer_best_match", passes.reasons.first().code)

        val fails = chain(Fixtures.emulator, "26.3").first()
        assertEquals(RendererId.MOBILEGLUES, fails.renderer)
        assertEquals("renderer_none_supported", fails.reasons.first().code)
        assertEquals("renderer_none_supported", chain(Fixtures.arm32, "26.3").first().reasons.first().code)
        assertFalse("renderer_none_supported" in codes(chain(Fixtures.mali, "26.3").first()))
    }

    @Test
    fun noneSupportedAlsoCoversARendererTheEngineDoesNotShipForThePhone() = runTest {
        val bare = Fixtures.autoSetup(Fixtures.catalog("native_vulkan", "zink"))
        val config = bare.fallbackChain(Fixtures.arm32, Fixtures.instance("1.20.1"), emptyList()).first()
        assertEquals(RendererId.ZINK, config.renderer)
        assertEquals("renderer_none_supported", config.reasons.first().code)
    }

    @Test
    fun maliOnVulkan11GetsNoNativeVulkanEvenWithTheExtensions() = runTest {
        val old = listOf("gl4es", "mobileglues", "zink")
        val modern = listOf("mobileglues", "zink")
        expectMatrix(
            Fixtures.mali,
            mapOf("1.12.2" to old, "1.16.5" to old, "1.20.1" to modern, "1.21.4" to modern, "26.2" to modern),
            OPENGL,
        )
        assertEquals(2560, chain(Fixtures.mali, "1.20.1").first().heapMb)
    }

    @Test
    fun thirtyTwoBitPhone() = runTest {
        expectMatrix(
            Fixtures.arm32,
            mapOf(
                "1.12.2" to listOf("gl4es", "mobileglues"),
                "1.16.5" to listOf("gl4es", "mobileglues"),
                "1.20.1" to listOf("mobileglues"),
                "1.21.4" to listOf("mobileglues"),
                "26.2" to listOf("mobileglues"),
            ),
            OPENGL,
        )
        val legacy = chain(Fixtures.arm32, "1.12.2")
        assertEquals("renderer_last_try", legacy[1].reasons.first().code)
        val modern = chain(Fixtures.arm32, "1.20.1").first()
        assertEquals("renderer_none_supported", modern.reasons.first().code)
        val latest = chain(Fixtures.arm32, "26.2").first()
        assertTrue(latest.reasons.single { it.code == "api_opengl_vulkan_unsupported" }.fallbackText.contains("lacks Vulkan"))
        assertEquals(696, latest.heapMb)
        assertTrue("heap_32bit_cap" in codes(latest))
        assertTrue("heap_low_for_mods" in codes(latest))
        assertEquals(listOf("-Xms512m", "-Xmx696m"), latest.jvmArgs.take(2))
        assertEquals(512, latest.minHeapMb)
    }

    @Test
    fun threeGbPhoneWithOlderGpu() = runTest {
        val old = listOf("gl4es", "zink", "mobileglues")
        val modern = listOf("zink", "mobileglues")
        expectMatrix(
            Fixtures.threeGb,
            mapOf("1.12.2" to old, "1.16.5" to old, "1.20.1" to modern, "1.21.4" to modern, "26.2" to modern),
            OPENGL,
        )
        val first = chain(Fixtures.threeGb, "1.20.1").first()
        assertEquals("renderer_best_match", first.reasons.first().code)
        assertEquals("MobileGlues", first.reasons.single { it.code == "renderer_not_supported" }.args["renderer"])
        assertEquals(960, first.heapMb)
        assertTrue("heap_low_for_mods" in codes(first))
        assertEquals("renderer_last_try", chain(Fixtures.threeGb, "1.20.1").last().reasons.first().code)
    }

    @Test
    fun jvmFlagsAndHeapArgs() = runTest {
        val config = chain(Fixtures.adrenoDynamicRendering, "1.21.4").first()
        assertEquals(
            listOf(
                "-Xms512m",
                "-Xmx3840m",
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:+UseG1GC",
                "-XX:MaxGCPauseMillis=50",
                "-XX:G1NewSizePercent=20",
                "-XX:G1ReservePercent=20",
                "-XX:G1HeapRegionSize=32M",
            ),
            config.jvmArgs,
        )
        assertTrue(codes(config).containsAll(listOf("heap_default", "jvm_short_pauses")))
        assertFalse("heap_low_for_mods" in codes(config))
        // The engine replaces -Xms from jvmArgs with minHeapMb, so the cap has to be there too.
        assertEquals(512, config.minHeapMb)
    }

    @Test
    fun aHeavyPackStartsWithMoreThanTheRamDefaultAndSaysWhy() = runTest {
        val pack = Fixtures.instance("1.12.2", Loader.FORGE)
        val fourGb = Fixtures.adrenoDynamicRendering.copy(totalMemBytes = 3_735_000_000)
        val bare = autoSetup.recommend(fourGb, pack)
        val heavy = autoSetup.recommend(fourGb, pack, modCount = 300)
        assertEquals(1280, bare.heapMb)
        assertEquals(1728, heavy.heapMb)
        assertTrue("-Xmx1728m" in heavy.jvmArgs)
        assertTrue("heap_pack" in codes(heavy))
        assertFalse("heap_pack" in codes(bare))
        val own = autoSetup.recommend(fourGb, pack.copy(settings = InstanceSettings(heapMbOverride = 1024)), modCount = 300)
        assertEquals(1024, own.heapMb)
        assertFalse("heap_pack" in codes(own))
    }

    @Test
    fun everyConfigExplainsItself() = runTest {
        listOf(Fixtures.adrenoDynamicRendering, Fixtures.adrenoNoDynamicRendering, Fixtures.mali, Fixtures.arm32, Fixtures.threeGb).forEach { device ->
            versions.forEach { v ->
                chain(device, v).forEach { config ->
                    val c = codes(config)
                    assertTrue(c.any { it.startsWith("renderer_") })
                    assertTrue(c.any { it.startsWith("api_") })
                    assertTrue(c.any { it.startsWith("heap_") })
                    assertTrue(config.reasons.all { it.fallbackText.isNotBlank() })
                }
            }
        }
    }

    @Test
    fun userOverridesWin() = runTest {
        val settings = InstanceSettings(rendererOverride = RendererId.ZINK, heapMbOverride = 3000, extraJvmArgs = listOf("-Dfoo=bar"))
        val configs = chain(Fixtures.adrenoDynamicRendering, "26.2", settings = settings)
        assertEquals(listOf("zink", "native_vulkan", "mobileglues"), ids(configs))
        val first = configs.first()
        assertEquals(OPENGL, first.graphicsApi)
        assertEquals("renderer_user_choice", first.reasons.first().code)
        assertEquals("You chose Zink for this game.", first.reasons.first().fallbackText)
        assertEquals(3000, first.heapMb)
        assertTrue("heap_user_choice" in codes(first))
        assertEquals(listOf("-Xms512m", "-Xmx3000m"), first.jvmArgs.take(2))
        assertEquals("-Dfoo=bar", first.jvmArgs.last())
        assertTrue("jvm_user_args" in codes(first))
    }

    @Test
    fun graphicsApiOverride() = runTest {
        val configs = chain(Fixtures.adrenoDynamicRendering, "26.2", settings = InstanceSettings(graphicsApiOverride = OPENGL))
        assertEquals(listOf("mobileglues", "zink"), ids(configs))
        assertTrue(configs.all { it.graphicsApi == OPENGL && "api_user_choice" in codes(it) })
    }

    @Test
    fun thirtyTwoBitHeapOverrideIsStillCapped() = runTest {
        val config = chain(Fixtures.arm32, "1.12.2", settings = InstanceSettings(heapMbOverride = 1000)).first()
        assertEquals(696, config.heapMb)
        assertTrue(codes(config).containsAll(listOf("heap_user_choice", "heap_32bit_cap")))
    }

    private fun outcome(
        renderer: RendererId,
        api: GraphicsApi,
        firstFrame: Boolean,
        crashed: Boolean,
        at: Long,
        device: DeviceProfile = Fixtures.adrenoDynamicRendering,
        version: String = "1.20.1",
        loader: Loader = Loader.FABRIC,
    ) = LaunchOutcome(device.deviceKey, version, loader, renderer, api, firstFrame, if (firstFrame) 10.0 else 0.0, crashed, at)

    @Test
    fun prefersWhatWorkedBefore() = runTest {
        val history = listOf(outcome(RendererId.ZINK, OPENGL, firstFrame = true, crashed = false, at = 1))
        val configs = chain(Fixtures.adrenoDynamicRendering, "1.20.1", history)
        assertEquals(listOf("zink", "mobileglues"), ids(configs))
        assertEquals("renderer_worked_before", configs.first().reasons.first().code)
    }

    @Test
    fun demotesEarlyCrashes() = runTest {
        val history = listOf(outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = false, crashed = true, at = 1))
        val configs = chain(Fixtures.adrenoDynamicRendering, "1.20.1", history)
        assertEquals(listOf("zink", "mobileglues"), ids(configs))
        assertTrue("renderer_crashed_before" in codes(configs.last()))
    }

    @Test
    fun aGameOrModCrashDoesNotDemoteTheRenderer() = runTest {
        val modCrash = outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = false, crashed = true, at = 1).copy(rendererFault = false)
        val configs = chain(Fixtures.adrenoDynamicRendering, "1.20.1", listOf(modCrash))
        assertEquals(listOf("mobileglues", "zink"), ids(configs))
        assertFalse("renderer_crashed_before" in configs.flatMap { codes(it) })
    }

    @Test
    fun latestDecisiveLaunchWins() = runTest {
        val recovered = listOf(
            outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = false, crashed = true, at = 1),
            outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = true, crashed = false, at = 2),
            outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = true, crashed = true, at = 3),
        )
        assertEquals(listOf("mobileglues", "zink"), ids(chain(Fixtures.adrenoDynamicRendering, "1.20.1", recovered)))
        assertEquals("renderer_worked_before", chain(Fixtures.adrenoDynamicRendering, "1.20.1", recovered).first().reasons.first().code)

        val mostRecentSuccessFirst = listOf(
            outcome(RendererId.MOBILEGLUES, OPENGL, firstFrame = true, crashed = false, at = 5),
            outcome(RendererId.ZINK, OPENGL, firstFrame = true, crashed = false, at = 9),
        )
        assertEquals(listOf("zink", "mobileglues"), ids(chain(Fixtures.adrenoDynamicRendering, "1.20.1", mostRecentSuccessFirst)))
    }

    @Test
    fun ignoresHistoryFromOtherPhonesVersionsAndLoaders() = runTest {
        val history = listOf(
            outcome(RendererId.ZINK, OPENGL, true, false, 1, device = Fixtures.mali),
            outcome(RendererId.ZINK, OPENGL, true, false, 2, version = "1.21.4"),
            outcome(RendererId.ZINK, OPENGL, true, false, 3, loader = Loader.FORGE),
        )
        assertEquals(listOf("mobileglues", "zink"), ids(chain(Fixtures.adrenoDynamicRendering, "1.20.1", history)))
    }

    @Test
    fun openGlSuccessDoesNotPushNativeVulkanDown() = runTest {
        val history = listOf(
            outcome(RendererId.MOBILEGLUES, OPENGL, true, false, 1, version = "26.2"),
            outcome(RendererId.NATIVE_VULKAN, VULKAN, true, true, 2, version = "26.2"),
        )
        val configs = chain(Fixtures.adrenoDynamicRendering, "26.2", history)
        assertEquals(listOf("native_vulkan", "mobileglues", "zink"), ids(configs))
        assertEquals(VULKAN, configs.first().graphicsApi)
    }

    @Test
    fun nativeVulkanDropsOnlyAfterAnEarlyCrash() = runTest {
        val crashed = listOf(outcome(RendererId.NATIVE_VULKAN, VULKAN, firstFrame = false, crashed = true, at = 1, version = "26.2"))
        val configs = chain(Fixtures.adrenoDynamicRendering, "26.2", crashed)
        assertEquals(listOf("mobileglues", "zink", "native_vulkan"), ids(configs))
        assertEquals(OPENGL, configs.first().graphicsApi)
        val crash = configs.first().reasons.single { it.code == "renderer_crashed_before" }
        assertEquals("Vulkan (built into Minecraft)", crash.args["renderer"])

        val fixedLater = crashed + outcome(RendererId.NATIVE_VULKAN, VULKAN, firstFrame = true, crashed = false, at = 2, version = "26.2")
        assertEquals("native_vulkan", ids(chain(Fixtures.adrenoDynamicRendering, "26.2", fixedLater)).first())
    }
}
