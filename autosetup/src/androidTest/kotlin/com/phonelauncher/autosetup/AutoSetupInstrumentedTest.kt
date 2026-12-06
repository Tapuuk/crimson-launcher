package com.phonelauncher.autosetup

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.device.AndroidDeviceScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class AutoSetupInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun recommendsForTheRealProfile() = runTest(timeout = 60.seconds) {
        val device = AndroidDeviceScanner(context, Dispatchers.IO).scan()
        val heap = HeapPolicyImpl()
        val autoSetup = AutoSetupImpl(context, heap, engineCatalog, Dispatchers.IO)
        listOf("1.12.2", "1.16.5", "1.20.1", "1.21.4", "26.2").forEach { version ->
            val instance = Instance(id = version, name = version, minecraftVersion = version, loader = Loader.FABRIC, createdAtEpochMs = 0)
            val chain = autoSetup.fallbackChain(device, instance)
            Log.i(TAG, "$version -> " + chain.joinToString { "${it.renderer}/${it.graphicsApi}" } +
                " heap=${chain.first().heapMb} reasons=" + chain.first().reasons.joinToString(" | ") { it.fallbackText })
            assertTrue(chain.isNotEmpty())
            assertEquals(chain.first(), autoSetup.recommend(device, instance))
            assertEquals(chain.size, chain.map { it.renderer }.distinct().size)
            assertTrue(chain.all { it.renderer in shipped })
            chain.forEach { assertEquals(it.renderer == RendererId.NATIVE_VULKAN, it.graphicsApi == GraphicsApi.VULKAN) }
            assertEquals(heap.defaultHeapMb(device), chain.first().heapMb)
            assertTrue(chain.first().jvmArgs.contains("-Xmx${heap.defaultHeapMb(device)}m"))
        }
        val vulkan = device.vulkan
        val expectNative = vulkan != null && !vulkan.isCpu && vulkan.atLeast(1, 2) &&
            listOf("VK_KHR_dynamic_rendering", "VK_KHR_synchronization2", "VK_EXT_vertex_attribute_divisor", "VK_KHR_push_descriptor").all(vulkan::has)
        val latest = autoSetup.recommend(device, Instance(id = "x", name = "x", minecraftVersion = "26.2", loader = Loader.VANILLA, createdAtEpochMs = 0))
        assertEquals(if (expectNative) GraphicsApi.VULKAN else GraphicsApi.OPENGL, latest.graphicsApi)
    }

    companion object {
        const val TAG = "AutoSetupTest"

        private val shipped = listOf(RendererId.MOBILEGLUES, RendererId.ZINK, RendererId.NATIVE_VULKAN, RendererId.ANGLE)

        /** The renderers the engine build ships today. */
        private val engineCatalog = object : RendererCatalog {
            override fun renderers() = shipped.map {
                RendererCapability(id = it, displayName = it.id, needsVulkan = it != RendererId.MOBILEGLUES)
            }
        }
    }
}
