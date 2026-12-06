package com.phonelauncher.autosetup

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.DeviceProfile

internal object Viability {

    /** ABIs the launcher's own process can load libraries for. */
    fun usableAbis(device: DeviceProfile): List<Abi> = device.abis.filter { device.is64Bit || !it.is64Bit }

    fun abiFits(device: DeviceProfile, renderer: RendererRule): Boolean =
        usableAbis(device).any { it in renderer.abiList }

    /** What [renderer] needs that [device] lacks, or null when it can run. A Vulkan renderer lists every missing extension and feature at once. */
    fun missing(device: DeviceProfile, renderer: RendererRule): Need? {
        if (!abiFits(device, renderer)) {
            return Need(
                text = "a different phone processor type",
                detail = "Needs ${renderer.abis.joinToString()}; phone has ${usableAbis(device).joinToString { it.androidName }}",
            )
        }
        renderer.minGles?.let { min ->
            val need = parseVersion(min)
            val have = device.gpu?.let { it.glesMajor to it.glesMinor } ?: (2 to 0)
            if (compare(have, need) < 0) {
                return Need("OpenGL ES $min", "Phone has OpenGL ES ${have.first}.${have.second}")
            }
        }
        renderer.vulkan?.let { vk ->
            val info = device.vulkan ?: return Need(vk.min?.let { "Vulkan $it" } ?: "Vulkan", "Phone has no Vulkan")
            val have = info.apiMajor to info.apiMinor
            if (vk.min != null && compare(have, parseVersion(vk.min)) < 0) {
                return Need("Vulkan ${vk.min}", "Phone has Vulkan ${info.apiMajor}.${info.apiMinor}")
            }
            if (info.isCpu || vk.notOn.any { info.deviceName.contains(it, ignoreCase = true) }) {
                return Need("a hardware Vulkan driver", "Phone's Vulkan driver is ${info.deviceName}")
            }
            // With only the version known (the native probe failed) the extensions and features are unknown, not absent.
            if (info.detailed) {
                val lacking = buildList {
                    vk.extensions.forEach { ext ->
                        val core = ext.coreSince?.let { compare(have, parseVersion(it)) >= 0 } ?: false
                        if (!core && !info.has(ext.name)) add(ext.name to ext.name)
                    }
                    if (info.features != null) {
                        vk.features.filterNot { info.hasFeature(it) }.forEach { add(it to "the $it feature") }
                    }
                }
                if (lacking.isNotEmpty()) {
                    val version = "${info.apiMajor}.${info.apiMinor}"
                    return Need(
                        text = if (lacking.size == 1) "a Vulkan feature (${lacking.single().first})" else "Vulkan features (${joinWords(lacking.map { it.first })})",
                        detail = "Phone has Vulkan $version without ${joinWords(lacking.map { it.second })}",
                    )
                }
            }
        }
        return null
    }

    private fun joinWords(items: List<String>) =
        if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + " and " + items.last()

    fun vulkanAtLeast(device: DeviceProfile, min: String): Boolean {
        val info = device.vulkan ?: return false
        return !info.isCpu && compare(info.apiMajor to info.apiMinor, parseVersion(min)) >= 0
    }

    private fun parseVersion(text: String): Pair<Int, Int> {
        val parts = text.split('.')
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    private fun compare(a: Pair<Int, Int>, b: Pair<Int, Int>): Int =
        compareValuesBy(a, b, { it.first }, { it.second })
}
