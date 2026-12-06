package com.phonelauncher.autosetup

import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Reason

/** Reason codes auto-setup produces; :app maps each to "reason_<code>". */
object Reasons {
    fun resolutionScale(percent: Int, shortSidePx: Int) = Reason(
        code = "resolution_scale",
        args = mapOf("percent" to percent.toString(), "pixels" to shortSidePx.toString()),
        fallbackText = "The game renders at $percent % of your screen, about $shortSidePx pixels on the short side, which keeps FPS up.",
    )

    fun sustainedPerformance() = Reason(
        code = "sustained_performance",
        fallbackText = "Your phone can hold steady clocks, so the game asks for them instead of short bursts.",
    )

    fun userRenderer(name: String) = Reason(
        code = "renderer_user_choice",
        args = mapOf("renderer" to name),
        fallbackText = "You chose $name for this game.",
    )

    fun nativeVulkan(version: String) = Reason(
        code = "renderer_native_vulkan",
        args = mapOf("version" to version),
        fallbackText = "Your phone supports Vulkan $version with the features Minecraft needs.",
    )

    fun bestMatch(name: String, minecraftVersion: String) = Reason(
        code = "renderer_best_match",
        args = mapOf("renderer" to name, "version" to minecraftVersion),
        fallbackText = "$name is the best match for Minecraft $minecraftVersion on your phone.",
    )

    fun workedBefore(name: String) = Reason(
        code = "renderer_worked_before",
        args = mapOf("renderer" to name),
        fallbackText = "$name worked for this game on your phone before.",
    )

    fun crashedBefore(name: String) = Reason(
        code = "renderer_crashed_before",
        args = mapOf("renderer" to name),
        fallbackText = "$name crashed on this phone before the game started, so it is tried last.",
    )

    fun backup(name: String, position: Int) = Reason(
        code = "renderer_backup",
        args = mapOf("renderer" to name, "position" to position.toString()),
        fallbackText = "$name is backup choice $position if the ones before it don't work.",
    )

    fun noneSupported(name: String, minecraftVersion: String) = Reason(
        code = "renderer_none_supported",
        args = mapOf("renderer" to name, "version" to minecraftVersion),
        fallbackText = "Your phone may not be able to run Minecraft $minecraftVersion. $name is the best try.",
    )

    fun notSupported(name: String, need: Need) = Reason(
        code = "renderer_not_supported",
        args = mapOf("renderer" to name, "need" to need.text),
        fallbackText = "$name was skipped because it needs ${need.text}.",
        detail = need.detail,
    )

    fun lastTry(name: String) = Reason(
        code = "renderer_last_try",
        args = mapOf("renderer" to name),
        fallbackText = "$name is the last thing to try.",
    )

    fun apiOpenGlVulkanUnsupported(need: Need) = Reason(
        code = "api_opengl_vulkan_unsupported",
        args = mapOf("need" to need.text),
        fallbackText = "Minecraft would crash on start with Vulkan here, because your phone lacks ${need.text}. It uses OpenGL instead.",
        detail = need.detail,
    )

    fun userVulkanUnsupported(need: Need) = Reason(
        code = "renderer_user_vulkan_unsupported",
        args = mapOf("need" to need.text),
        fallbackText = "You chose Vulkan, but your phone lacks ${need.text}. The game may crash on start.",
        detail = need.detail,
    )

    fun userRendererUnavailable(name: String) = Reason(
        code = "renderer_user_choice_unavailable",
        args = mapOf("renderer" to name),
        fallbackText = "$name is not in this app, so a different one was picked.",
    )

    fun userRendererWrongVersion(name: String, version: String) = Reason(
        code = "renderer_user_choice_wrong_version",
        args = mapOf("renderer" to name, "version" to version),
        fallbackText = "$name can't run $version, so Auto picked another.",
    )

    fun skippedForSodium(name: String, mod: String) = Reason(
        code = "renderer_skipped_for_sodium",
        args = mapOf("renderer" to name, "mod" to mod),
        fallbackText = "Skipped $name: $mod needs more OpenGL than it has.",
    )

    fun notShipped(name: String) = Reason(
        code = "renderer_not_shipped",
        args = mapOf("renderer" to name),
        fallbackText = "$name is not in this app yet.",
    )

    fun apiVulkanIgnored(minecraftVersion: String) = Reason(
        code = "api_vulkan_ignored",
        args = mapOf("version" to minecraftVersion),
        fallbackText = "Minecraft $minecraftVersion can't draw with Vulkan, so it uses OpenGL.",
    )

    fun userApi(api: GraphicsApi) = Reason(
        code = "api_user_choice",
        args = mapOf("api" to api.label),
        fallbackText = "You chose ${api.label} for this game.",
    )

    fun apiVulkan() = Reason(
        code = "api_vulkan",
        fallbackText = "Minecraft draws with Vulkan.",
    )

    fun apiOpenGlForced() = Reason(
        code = "api_opengl_forced",
        fallbackText = "Minecraft is set to OpenGL so it doesn't try Vulkan and crash.",
    )

    fun apiOpenGl() = Reason(
        code = "api_opengl",
        fallbackText = "This Minecraft version draws with OpenGL.",
    )

    fun heapDefault(heapMb: Int, totalMb: Long) = Reason(
        code = "heap_default",
        args = mapOf("heap" to heapMb.toString(), "total" to totalMb.toString()),
        fallbackText = "The game gets $heapMb MB, about a third of your phone's $totalMb MB of memory.",
    )

    fun heapPack(heapMb: Int, mods: Int, totalMb: Long) = Reason(
        code = "heap_pack",
        args = mapOf("heap" to heapMb.toString(), "mods" to mods.toString(), "total" to totalMb.toString()),
        fallbackText = "The game gets $heapMb MB: $mods mods need more than a third of your phone's $totalMb MB of memory gives.",
    )

    fun heapUser(heapMb: Int) = Reason(
        code = "heap_user_choice",
        args = mapOf("heap" to heapMb.toString()),
        fallbackText = "You set the game's memory to $heapMb MB.",
    )

    fun heapClamped(askedMb: Int, heapMb: Int, minMb: Int, maxMb: Int) = Reason(
        code = "heap_clamped",
        args = mapOf("asked" to askedMb.toString(), "heap" to heapMb.toString(), "min" to minMb.toString(), "max" to maxMb.toString()),
        fallbackText = "$askedMb MB won't work on this phone, so the game gets $heapMb MB (between $minMb and $maxMb MB).",
    )

    fun heap32BitCap(capMb: Int) = Reason(
        code = "heap_32bit_cap",
        args = mapOf("cap" to capMb.toString()),
        fallbackText = "Your phone runs 32-bit apps, which can use at most $capMb MB.",
    )

    fun heapLowForMods(heapMb: Int) = Reason(
        code = "heap_low_for_mods",
        args = mapOf("heap" to heapMb.toString()),
        fallbackText = "$heapMb MB is low. Games with mods will likely not work.",
    )

    fun jvmShortPauses() = Reason(
        code = "jvm_short_pauses",
        fallbackText = "Uses Java settings that keep game pauses short.",
    )

    fun jvmUserArgs() = Reason(
        code = "jvm_user_args",
        fallbackText = "Your own Java settings are added at the end.",
    )

    private val GraphicsApi.label: String
        get() = when (this) {
            GraphicsApi.OPENGL -> "OpenGL"
            GraphicsApi.VULKAN -> "Vulkan"
        }
}

/** Something a renderer needs that the phone lacks, in plain words plus a technical detail. */
data class Need(val text: String, val detail: String)
