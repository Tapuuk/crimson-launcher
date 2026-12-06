package com.phonelauncher.autosetup

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi.OPENGL
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuEnvTest {
    private val autoSetup = Fixtures.autoSetup(Fixtures.engineCatalog)

    private suspend fun config(device: DeviceProfile, renderer: RendererId, history: List<LaunchOutcome> = emptyList(), version: String = "1.20.1"): LaunchConfig =
        autoSetup.fallbackChain(device, Fixtures.instance(version, settings = InstanceSettings(rendererOverride = renderer)), history)
            .single { it.renderer == renderer }

    private fun crash(
        device: DeviceProfile,
        renderer: RendererId,
        firstFrame: Boolean,
        at: Long,
        driverEnv: Boolean = true,
        rendererFault: Boolean = true,
    ) = LaunchOutcome(
        device.deviceKey, "1.20.1", Loader.FABRIC, renderer, OPENGL, firstFrame, if (firstFrame) 10.0 else 0.0, !firstFrame, at,
        rendererFault = !firstFrame && rendererFault, driverEnv = driverEnv,
    )

    private val maliVulkan12 = Fixtures.mali.copy(vulkan = Fixtures.mali.vulkan!!.copy(apiMinor = 2))

    private val LaunchConfig.turnip get() = driverEnv["POJAV_LOAD_TURNIP"]
    private val LaunchConfig.angle get() = driverEnv["PL_MG_ENABLE_ANGLE"]

    @Test
    fun zinkOnAdreno6xxTo7xxLoadsTurnip() = runTest {
        listOf(Fixtures.adrenoDynamicRendering, Fixtures.adrenoNoDynamicRendering).forEach { device ->
            val zink = config(device, RendererId.ZINK)
            assertEquals(device.model, "1", zink.turnip)
            assertTrue("driver_turnip" in zink.reasons.map { it.code })
            assertTrue(zink.env.isEmpty())
        }
    }

    // TODO(device-test): lift adrenoMax once a device test covers Adreno 8xx.
    @Test
    fun noTurnipOnAdreno8xxYet() = runTest {
        val adreno830 = Fixtures.adrenoDynamicRendering.copy(gpu = Fixtures.adrenoDynamicRendering.gpu!!.copy(renderer = "Adreno (TM) 830"))
        assertNull(config(adreno830, RendererId.ZINK).turnip)
    }

    @Test
    fun noTurnipOffAdreno6xxTo7xxOrWithMobileGlues() = runTest {
        assertNull(config(Fixtures.threeGb, RendererId.ZINK).turnip)
        assertNull(config(Fixtures.mali, RendererId.ZINK).turnip)
        listOf(Fixtures.adrenoDynamicRendering, Fixtures.mali, Fixtures.threeGb).forEach { device ->
            autoSetup.fallbackChain(device, Fixtures.instance("1.20.1")).filter { it.renderer != RendererId.ZINK }.forEach {
                assertNull("${device.model} ${it.renderer}", it.turnip)
            }
        }
    }

    @Test
    fun noTurnipWhereTheEngineCantLoadIt() = runTest {
        assertNull(config(Fixtures.adrenoDynamicRendering.copy(androidSdk = 27), RendererId.ZINK).turnip)
        val arm32 = Fixtures.adrenoDynamicRendering.copy(is64Bit = false, abis = listOf(Abi.ARMEABI_V7A))
        assertNull(config(arm32, RendererId.ZINK).turnip)
    }

    @Test
    fun turnipStaysOffWhileTheLatestLaunchWithItCrashedInTheRenderer() = runTest {
        val device = Fixtures.adrenoDynamicRendering
        val crashed = listOf(crash(device, RendererId.ZINK, firstFrame = false, at = 1))
        val zink = config(device, RendererId.ZINK, crashed)
        assertNull(zink.turnip)
        assertFalse("driver_turnip" in zink.reasons.map { it.code })

        val laterWithoutTurnip = crashed + crash(device, RendererId.ZINK, firstFrame = true, at = 2, driverEnv = false)
        assertNull(config(device, RendererId.ZINK, laterWithoutTurnip).turnip)

        val workedLaterWithTurnip = crashed + crash(device, RendererId.ZINK, firstFrame = true, at = 3)
        assertEquals("1", config(device, RendererId.ZINK, workedLaterWithTurnip).turnip)

        val otherRenderer = listOf(crash(device, RendererId.MOBILEGLUES, firstFrame = false, at = 1))
        assertEquals("1", config(device, RendererId.ZINK, otherRenderer).turnip)
    }

    @Test
    fun aGameOrModCrashKeepsTurnip() = runTest {
        val device = Fixtures.adrenoDynamicRendering
        val modCrash = listOf(crash(device, RendererId.ZINK, firstFrame = false, at = 1, rendererFault = false))
        assertEquals("1", config(device, RendererId.ZINK, modCrash).turnip)
    }

    @Test
    fun mobileGluesUsesAngleOnMaliWithVulkan12Only() = runTest {
        val mali = config(maliVulkan12, RendererId.MOBILEGLUES)
        assertEquals("1", mali.angle)
        assertTrue("driver_angle" in mali.reasons.map { it.code })
        val maliVulkan11 = config(Fixtures.mali, RendererId.MOBILEGLUES)
        assertNull(maliVulkan11.angle)
        assertFalse("driver_angle" in maliVulkan11.reasons.map { it.code })
        assertNull(config(Fixtures.adrenoDynamicRendering, RendererId.MOBILEGLUES).angle)
        assertNull(config(Fixtures.threeGb, RendererId.MOBILEGLUES).angle)
        assertNull(config(maliVulkan12, RendererId.ZINK).angle)
        assertNull(config(maliVulkan12, RendererId.GL4ES, version = "1.12.2").angle)
    }

    @Test
    fun angleStaysOffOnceMobileGluesCrashedBeforeItsFirstFrame() = runTest {
        val history = listOf(crash(maliVulkan12, RendererId.MOBILEGLUES, firstFrame = false, at = 1))
        assertNull(config(maliVulkan12, RendererId.MOBILEGLUES, history).angle)
    }

    @Test
    fun readsTheAdrenoModelNumber() {
        assertEquals(740, GpuEnvRule.adrenoModel("Adreno (TM) 740"))
        assertEquals(830, GpuEnvRule.adrenoModel("Adreno (TM) 830"))
        assertEquals(618, GpuEnvRule.adrenoModel("Qualcomm Adreno 618"))
        assertNull(GpuEnvRule.adrenoModel("Mali-G57 MC2"))
        assertNull(GpuEnvRule.adrenoModel("Adreno (TM)"))
    }
}
