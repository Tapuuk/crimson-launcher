package com.phonelauncher.autosetup

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GpuInfo
import com.phonelauncher.core.model.GpuVendor
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.VulkanInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

object Fixtures {
    val rules: AutoSetupRules by lazy { AutoSetupRules.parse(File("src/main/assets/autosetup/rules.json").readText()) }

    fun catalog(vararg ids: String) = object : RendererCatalog {
        override fun renderers() = ids.map { RendererCapability(id = RendererId(it), displayName = it, needsVulkan = it in VULKAN_BASED) }
    }

    private val VULKAN_BASED = setOf("native_vulkan", "zink", "angle")

    /** Every renderer the rules know. */
    val fullCatalog = catalog("native_vulkan", "mobileglues", "zink", "gl4es")

    /** What the engine build ships, read from its renderers.json. */
    val engineCatalog = object : RendererCatalog {
        private val parsed by lazy {
            val root = Json.parseToJsonElement(File("../engine/src/main/assets/engine/renderers.json").readText()).jsonObject
            root.getValue("renderers").jsonArray.map {
                Json { ignoreUnknownKeys = true }.decodeFromJsonElement(RendererCapability.serializer(), it.jsonObject.getValue("capability"))
            }
        }

        override fun renderers() = parsed
    }

    fun autoSetup(catalog: RendererCatalog = fullCatalog) = AutoSetupImpl({ rules }, HeapPolicyImpl(), catalog, Dispatchers.Unconfined)

    fun device(
        model: String,
        totalMemBytes: Long,
        is64Bit: Boolean = true,
        abis: List<Abi> = if (is64Bit) listOf(Abi.ARM64_V8A, Abi.ARMEABI_V7A) else listOf(Abi.ARMEABI_V7A),
        gpu: GpuInfo? = null,
        vulkan: VulkanInfo? = null,
    ) = DeviceProfile(
        manufacturer = "Test",
        model = model,
        socModel = null,
        hardware = "hw",
        androidSdk = 34,
        androidRelease = "14",
        buildFingerprint = "test/$model/1",
        abis = abis,
        is64Bit = is64Bit,
        cpuCores = 8,
        cpuMaxFreqKhz = List(8) { null },
        totalMemBytes = totalMemBytes,
        gpu = gpu,
        vulkan = vulkan,
        thermalHeadroomAvailable = true,
        scannedAtEpochMs = 0,
    )

    private fun gpu(vendor: GpuVendor, renderer: String, major: Int, minor: Int) = GpuInfo(
        vendor = vendor,
        vendorString = vendor.name,
        renderer = renderer,
        glVersionString = "OpenGL ES $major.$minor",
        glesMajor = major,
        glesMinor = minor,
    )

    private fun vulkan(major: Int, minor: Int, name: String, vararg extensions: String) = VulkanInfo(
        apiMajor = major,
        apiMinor = minor,
        apiPatch = 0,
        driverVersion = "1.0.0",
        deviceName = name,
        extensions = listOf("VK_KHR_swapchain") + extensions,
    )

    /** Snapdragon 8 Gen 2 class, 12 GB. */
    val adrenoDynamicRendering = device(
        model = "adreno740",
        totalMemBytes = 11_300_000_000,
        gpu = gpu(GpuVendor.QUALCOMM_ADRENO, "Adreno (TM) 740", 3, 2),
        vulkan = vulkan(1, 3, "Adreno (TM) 740", "VK_KHR_dynamic_rendering", "VK_KHR_synchronization2", "VK_KHR_push_descriptor", "VK_EXT_vertex_attribute_divisor"),
    )

    /** Vulkan 1.2 but without VK_KHR_dynamic_rendering, 6 GB. */
    val adrenoNoDynamicRendering = device(
        model = "adreno650",
        totalMemBytes = 5_620_000_000,
        gpu = gpu(GpuVendor.QUALCOMM_ADRENO, "Adreno (TM) 650", 3, 2),
        vulkan = vulkan(1, 2, "Adreno (TM) 650", "VK_KHR_push_descriptor", "VK_KHR_timeline_semaphore"),
    )

    /** Mali-G57 on a Vulkan 1.1 driver that still exposes the extensions Minecraft's Vulkan backend needs, 8 GB. */
    val mali = device(
        model = "maliG57",
        totalMemBytes = 7_520_000_000,
        gpu = gpu(GpuVendor.ARM_MALI, "Mali-G57 MC2", 3, 2),
        vulkan = vulkan(1, 1, "Mali-G57 MC2", "VK_KHR_dynamic_rendering", "VK_KHR_synchronization2", "VK_KHR_push_descriptor", "VK_EXT_vertex_attribute_divisor"),
    )

    /** 32-bit-only phone, no Vulkan, 4 GB (the 696 MB cap applies). */
    val arm32 = device(
        model = "maliT720",
        totalMemBytes = 3_735_000_000,
        is64Bit = false,
        gpu = gpu(GpuVendor.ARM_MALI, "Mali-T720", 3, 1),
    )

    /** 3 GB phone with an older GPU: GLES 3.0 and Vulkan 1.1. */
    val threeGb = device(
        model = "adreno308",
        totalMemBytes = 2_801_000_000,
        gpu = gpu(GpuVendor.QUALCOMM_ADRENO, "Adreno (TM) 308", 3, 0),
        vulkan = vulkan(1, 1, "Adreno (TM) 308"),
    )

    /** emulator-5558 with -gpu host on an M1 Pro: GLES 3.0 through the translator, Vulkan 1.3 through GFXStream. */
    val emulator = device(
        model = "sdk_gphone64_arm64",
        totalMemBytes = 4_100_000_000,
        gpu = gpu(GpuVendor.OTHER, "Android Emulator OpenGL ES Translator (Apple M1 Pro)", 3, 0),
        vulkan = vulkan(1, 3, "Goldfish GFXStream (Apple M1 Pro)", "VK_KHR_dynamic_rendering"),
    )

    fun instance(version: String, loader: Loader = Loader.FABRIC, settings: InstanceSettings = InstanceSettings()) = Instance(
        id = "i-$version",
        name = "Test $version",
        minecraftVersion = version,
        loader = loader,
        createdAtEpochMs = 0,
        settings = settings,
    )
}
