package com.phonelauncher.core.model

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class RendererId(val id: String) {
    override fun toString(): String = id

    companion object {
        val GL4ES = RendererId("gl4es")
        val MOBILEGLUES = RendererId("mobileglues")
        val ZINK = RendererId("zink")
        val ANGLE = RendererId("angle")
        val LTW = RendererId("ltw")
        /** Mojang's own Vulkan backend, no translation layer. */
        val NATIVE_VULKAN = RendererId("native_vulkan")
    }
}

@Serializable
enum class GraphicsApi { OPENGL, VULKAN }

/** One entry of assets/renderers.json. */
@Serializable
data class RendererCapability(
    val id: RendererId,
    val displayName: String,
    /** Highest desktop OpenGL version it exposes, e.g. "4.6"; null when it is not a GL renderer. */
    val maxGlVersion: String? = null,
    val needsVulkan: Boolean,
    val minecraft: VersionRange = VersionRange(),
    val abis: List<Abi> = listOf(Abi.ARM64_V8A),
    /** False while any value above is still a TODO(device-test) guess. */
    val verified: Boolean = false,
    val notes: String? = null,
)

/**
 * Why an automatic choice was made. [code] maps to a string resource "reason_<code>" in the UI;
 * [args] fill its placeholders; [fallbackText] is shown when no resource exists.
 */
@Serializable
data class Reason(
    val code: String,
    val args: Map<String, String> = emptyMap(),
    val fallbackText: String,
    val detail: String? = null,
)

@Serializable
data class LaunchConfig(
    val renderer: RendererId,
    val graphicsApi: GraphicsApi,
    val heapMb: Int,
    val jvmArgs: List<String>,
    val env: Map<String, String>,
    val reasons: List<Reason>,
    /** -Xms; null means the same as [heapMb]. */
    val minHeapMb: Int? = null,
    val display: DisplayConfig = DisplayConfig(),
    /** GPU driver switches auto-setup picked for this phone (Turnip, ANGLE). The engine applies them even where [env] can't. */
    val driverEnv: Map<String, String> = emptyMap(),
    /** The skin an offline player keeps on the phone, which versions before 1.7.6 show in game. */
    val playerSkin: PlayerSkin? = null,
)

@Serializable
data class PlayerSkin(val path: String, val slim: Boolean)

/** How the game window is set up on the phone. */
@Serializable
data class DisplayConfig(
    /** Share of the screen's pixels per side that the game renders; 1 is native. */
    val resolutionScale: Float = 1f,
    /** Asks Android for steady clocks instead of peak ones, where the phone supports it. */
    val sustainedPerformance: Boolean = false,
    /** Draws the game under the camera notch instead of leaving that strip black. */
    val drawUnderCutout: Boolean = true,
    /** Minecraft's maxFps option; null leaves the game's own setting. */
    val maxFps: Int? = null,
)

/** One finished launch, kept per phone so auto-setup can prefer what worked before. */
@Serializable
data class LaunchOutcome(
    val deviceKey: String,
    val minecraftVersion: String,
    val loader: Loader,
    val renderer: RendererId,
    val graphicsApi: GraphicsApi,
    val firstFrameReached: Boolean,
    val minutesPlayed: Double,
    val crashed: Boolean,
    val atEpochMs: Long,
    /** The crash points at the renderer: a native crash, or a Java crash before the first frame the crash doctor blames on it. */
    val rendererFault: Boolean = crashed,
    /** [LaunchConfig.driverEnv] was set for this launch. */
    val driverEnv: Boolean = false,
)

/** The renderers this build actually ships. The engine implements it. */
interface RendererCatalog {
    fun renderers(): List<RendererCapability>
}

/** Only ever recommends renderers from [RendererCatalog]; suspends because rules load from assets. */
interface AutoSetup {
    suspend fun recommend(
        device: DeviceProfile,
        instance: Instance,
        history: List<LaunchOutcome> = emptyList(),
        modCount: Int = 0,
        mods: List<InstalledMod> = emptyList(),
    ): LaunchConfig

    /**
     * Configs to try in order; the first equals [recommend]. [modCount] is how many mods load, which sizes the
     * automatic heap; [mods] lets it skip renderers an installed mod can't run on.
     */
    suspend fun fallbackChain(
        device: DeviceProfile,
        instance: Instance,
        history: List<LaunchOutcome> = emptyList(),
        modCount: Int = 0,
        mods: List<InstalledMod> = emptyList(),
    ): List<LaunchConfig>
}

/** Hard rule 1: the RAM default and its limits. */
/** A pack that asks for [neededMb] of heap on a device whose game can get at most [availableMb]. */
data class MemoryShortfall(val neededMb: Int, val availableMb: Int)

interface HeapPolicy {
    fun defaultHeapMb(device: DeviceProfile): Int
    fun maxHeapMb(device: DeviceProfile): Int
    fun minHeapMb(): Int

    /** The heap a game of [modCount] mods starts with when the player set none: the RAM default, or more for a heavy pack. */
    fun startHeapMb(device: DeviceProfile, minecraftVersion: String, loader: Loader, modCount: Int): Int = defaultHeapMb(device)

    /** What a pack of [modCount] mods needs and this device can give, when the need is above [maxHeapMb]; null when it fits. */
    fun memoryShortfall(device: DeviceProfile, minecraftVersion: String, loader: Loader, modCount: Int): MemoryShortfall? = null

    /** True when the heap is under 1,024 MB and modded play is unlikely to work. */
    fun isTooLowForMods(heapMb: Int): Boolean

    companion object {
        const val FRACTION = 0.36
        const val STEP_MB = 64
        const val CAP_32BIT_MB = 696
        const val MODDED_MIN_MB = 1024
    }
}
