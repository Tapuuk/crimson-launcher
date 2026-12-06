package com.phonelauncher.autosetup

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GpuVendor
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.MinecraftVersion
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.WeeklySnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// TODO(device-test): the era thresholds and renderer needs in rules.json hold on an Adreno 830 phone; other GPUs are unchecked.
@Serializable
data class AutoSetupRules(
    val schemaVersion: Int,
    val eras: List<EraRule>,
    val renderers: List<RendererRule>,
    /** Added at the end of every chain whose ABI they fit, so each chain reaches a renderer the engine ships. */
    val lastResort: List<String> = emptyList(),
    val jvmFlags: List<String>,
    val xmsMaxMb: Int,
) {
    init {
        require(schemaVersion == SCHEMA_VERSION) { "Unsupported autosetup rules schema $schemaVersion" }
        require(eras.isNotEmpty()) { "Autosetup rules have no eras" }
        val known = renderers.map { it.id }.toSet()
        eras.forEach { era -> era.renderers.forEach { require(it in known) { "Era ${era.id} names unknown renderer $it" } } }
        lastResort.forEach { require(it in known) { "lastResort names unknown renderer $it" } }
    }

    fun renderer(id: String): RendererRule? = renderers.firstOrNull { it.id == id }

    fun eraFor(minecraftVersion: String): EraRule {
        MinecraftVersion.parseOrNull(minecraftVersion)?.let { parsed ->
            val release = parsed.copy(qualifier = null)
            return eras.firstOrNull { era ->
                val since = era.since?.let(MinecraftVersion::parseOrNull) ?: return@firstOrNull true
                release >= since.copy(qualifier = null)
            } ?: eras.last()
        }
        WeeklySnapshot.parseOrNull(minecraftVersion)?.let { weekly ->
            return eras.firstOrNull { era ->
                if (era.since == null) return@firstOrNull true
                val since = era.weeklySnapshotSince?.let(WeeklySnapshot::parseOrNull) ?: return@firstOrNull false
                weekly >= since
            } ?: eras.last()
        }
        return eras.last()
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val ASSET_PATH = "autosetup/rules.json"

        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): AutoSetupRules = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class EraRule(
    val id: String,
    val since: String? = null,
    /** Weekly snapshot ids like "20w45a" that belong to this era; null when none do. */
    val weeklySnapshotSince: String? = null,
    /** True when the game itself can draw with Vulkan, so its graphics API option must be set. */
    val gameHasVulkanBackend: Boolean = false,
    val renderers: List<String>,
)

@Serializable
data class RendererRule(
    val id: String,
    val name: String,
    val api: GraphicsApi,
    val abis: List<String>,
    val minGles: String? = null,
    val vulkan: VulkanNeed? = null,
    val env: Map<String, String> = emptyMap(),
    /** Driver switches for some GPUs; dropped while the latest launch with them crashed before the first frame. */
    val gpuEnv: List<GpuEnvRule> = emptyList(),
) {
    val rendererId: RendererId get() = RendererId(id)
    val abiList: List<Abi> get() = abis.mapNotNull(Abi::fromAndroidName)
}

@Serializable
data class GpuEnvRule(
    val vendor: GpuVendor,
    /** Adreno model number range, e.g. 600 to 899; ignored for other vendors. */
    val adrenoMin: Int? = null,
    val adrenoMax: Int? = null,
    val minSdk: Int? = null,
    /** ABIs the game process may run as; empty means any. */
    val abis: List<String> = emptyList(),
    /** Lowest Vulkan version the driver switch needs, e.g. "1.2" for ANGLE's Vulkan backend. */
    val vulkanMin: String? = null,
    val env: Map<String, String>,
    val reason: Reason,
) {
    fun matches(device: DeviceProfile): Boolean {
        val gpu = device.gpu ?: return false
        if (gpu.vendor != vendor) return false
        if (minSdk != null && device.androidSdk < minSdk) return false
        if (abis.isNotEmpty() && Viability.usableAbis(device).firstOrNull()?.androidName !in abis) return false
        if (vulkanMin != null && !Viability.vulkanAtLeast(device, vulkanMin)) return false
        if (adrenoMin != null || adrenoMax != null) {
            val model = adrenoModel(gpu.renderer) ?: return false
            if (adrenoMin != null && model < adrenoMin) return false
            if (adrenoMax != null && model > adrenoMax) return false
        }
        return true
    }

    companion object {
        private val ADRENO = Regex("""Adreno\D*(\d{3,4})""", RegexOption.IGNORE_CASE)

        /** "Adreno (TM) 740" to 740; null when the GL renderer string names no Adreno model. */
        fun adrenoModel(glRenderer: String): Int? = ADRENO.find(glRenderer)?.groupValues?.get(1)?.toInt()
    }
}

/** [notOn]: Vulkan device names, matched as substrings, of emulated drivers the renderer crashes on. CPU (software) devices never qualify. */
@Serializable
data class VulkanNeed(
    val min: String? = null,
    val extensions: List<ExtensionNeed> = emptyList(),
    /** Device features by Vulkan name, checked when the probe read them. */
    val features: List<String> = emptyList(),
    val notOn: List<String> = emptyList(),
)

/** A device extension; a device whose Vulkan version is at least [coreSince] has it built in. */
@Serializable
data class ExtensionNeed(val name: String, val coreSince: String? = null)
