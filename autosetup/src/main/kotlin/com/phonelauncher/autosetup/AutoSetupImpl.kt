package com.phonelauncher.autosetup

import com.phonelauncher.core.model.IoDispatcher
import android.content.Context
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.RendererId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

class NoShippedRendererException(message: String) : IllegalStateException(message)

@Singleton
class AutoSetupImpl internal constructor(
    private val rulesProvider: () -> AutoSetupRules,
    private val heapPolicy: HeapPolicyImpl,
    private val catalog: RendererCatalog,
    private val io: CoroutineDispatcher,
) : AutoSetup {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        heapPolicy: HeapPolicyImpl,
        catalog: RendererCatalog,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        { context.assets.open(AutoSetupRules.ASSET_PATH).bufferedReader().use { AutoSetupRules.parse(it.readText()) } },
        heapPolicy,
        catalog,
        io,
    )

    private val loadLock = Mutex()

    @Volatile
    private var loaded: AutoSetupRules? = null

    private suspend fun rules(): AutoSetupRules =
        loaded ?: loadLock.withLock { loaded ?: withContext(io) { rulesProvider() }.also { loaded = it } }

    override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>): LaunchConfig =
        fallbackChain(device, instance, history, modCount, mods).first()

    override suspend fun fallbackChain(
        device: DeviceProfile,
        instance: Instance,
        history: List<LaunchOutcome>,
        modCount: Int,
        mods: List<InstalledMod>,
    ): List<LaunchConfig> {
        val rules = rules()
        val catalogEntries = withContext(io) { catalog.renderers() }
        val version = instance.minecraftVersion
        val era = rules.eraFor(version)
        val shipped = catalogEntries.filter { it.minecraft.admits(version) }.associateBy { it.id.id }
        fun ships(renderer: RendererRule) = renderer.id in shipped

        val settings = instance.settings
        val eraAll = era.renderers.mapNotNull(rules::renderer)
        val eraRenderers = eraAll.filter(::ships)
        val lastResort = rules.lastResort.mapNotNull(rules::renderer).filter { ships(it) && Viability.abiFits(device, it) }
        if (eraRenderers.isEmpty() && lastResort.isEmpty()) {
            throw NoShippedRendererException(
                "No renderer for Minecraft $version ships in this build. Rules want ${era.renderers}; the engine has ${shipped.keys}.",
            )
        }

        val vulkanOverrideIgnored = settings.graphicsApiOverride == GraphicsApi.VULKAN && !era.gameHasVulkanBackend
        val apiOverride = settings.graphicsApiOverride.takeUnless { vulkanOverrideIgnored }
        val sodium = SodiumMods.find(mods)
        fun sodiumBlocks(renderer: RendererRule) = sodium != null && renderer.rendererId == RendererId.GL4ES
        val usable = eraRenderers.filterNot(::sodiumBlocks).ifEmpty { eraRenderers }
        val candidates = when (apiOverride) {
            GraphicsApi.OPENGL -> usable.filter { it.api == GraphicsApi.OPENGL }.ifEmpty { usable }
            else -> usable
        }

        val local = LocalHistory(history, device.deviceKey, instance)
        fun standing(renderer: RendererRule) = local.standing(renderer.rendererId, renderer.api)

        val viable = candidates.filter { Viability.missing(device, it) == null }
        val byHistory = local.order(viable) { it.rendererId to it.api }
        val ordered = if (era.gameHasVulkanBackend) {
            val pinned = viable.filter { it.api == GraphicsApi.VULKAN && standing(it) != LocalHistory.Standing.CRASHED_EARLY }
            pinned + (byHistory - pinned.toSet())
        } else {
            byHistory
        }
        val userVulkan = if (apiOverride == GraphicsApi.VULKAN) candidates.firstOrNull { it.api == GraphicsApi.VULKAN } else null
        val noneSupported = ordered.isEmpty() && userVulkan == null
        val base = if (ordered.isEmpty()) lastResort.ifEmpty { candidates.take(1) } else ordered + lastResort

        val requested = settings.rendererOverride
        val userRenderer = requested?.let { id ->
            rules.renderer(id.id)?.takeIf(::ships)
                ?: shipped[id.id]?.takeIf { rules.renderer(id.id) == null }?.let {
                    RendererRule(id = id.id, name = it.displayName, api = GraphicsApi.OPENGL, abis = emptyList())
                }
        }
        val userRendererUnavailable = requested != null && userRenderer == null
        val chain = (listOfNotNull(userRenderer, userVulkan) + base).distinctBy { it.id }

        val vulkanBlocker = if (era.gameHasVulkanBackend && apiOverride == null) {
            eraRenderers.firstOrNull { it.api == GraphicsApi.VULKAN }?.let { Viability.missing(device, it) }
        } else {
            null
        }
        val heap = heapChoice(device, instance, modCount)
        val jvm = jvmChoice(rules, heap.mb, settings.activeJvmArgs)
        val (display, displayReasons) = PerformanceDefaults.choose(device)

        return chain.mapIndexed { index, renderer ->
            val gpuEnv = renderer.gpuEnv.filter { it.matches(device) }
                .takeUnless { local.driverEnvCrashedEarly(renderer.rendererId, renderer.api) }.orEmpty()
            val rendererReasons = buildList {
                if (index == 0) {
                    add(
                        when {
                            renderer == userRenderer -> Reasons.userRenderer(renderer.name)
                            renderer == userVulkan -> Viability.missing(device, renderer)?.let(Reasons::userVulkanUnsupported)
                                ?: Reasons.nativeVulkan(device.vulkanVersion())
                            noneSupported && Viability.missing(device, renderer) != null -> Reasons.noneSupported(renderer.name, version)
                            standing(renderer) == LocalHistory.Standing.WORKED -> Reasons.workedBefore(renderer.name)
                            renderer.api == GraphicsApi.VULKAN && device.vulkan != null -> Reasons.nativeVulkan(device.vulkanVersion())
                            else -> Reasons.bestMatch(renderer.name, version)
                        },
                    )
                    if (userRendererUnavailable) {
                        val other = catalogEntries.firstOrNull { it.id == requested }
                        add(other?.let { Reasons.userRendererWrongVersion(it.displayName, version) } ?: Reasons.userRendererUnavailable(requested!!.id))
                    }
                    if (renderer != userRenderer && renderer != userVulkan) {
                        eraAll.takeWhile { it.id != renderer.id }.forEach { ahead ->
                            val need = if (ahead in candidates) Viability.missing(device, ahead) else null
                            when {
                                !ships(ahead) -> add(Reasons.notShipped(ahead.name))
                                sodium != null && sodiumBlocks(ahead) && ahead !in candidates -> add(Reasons.skippedForSodium(ahead.name, SodiumMods.name(sodium)))
                                ahead !in candidates -> Unit
                                need != null -> add(Reasons.notSupported(ahead.name, need))
                                standing(ahead) == LocalHistory.Standing.CRASHED_EARLY -> add(Reasons.crashedBefore(ahead.name))
                            }
                        }
                    }
                } else if (renderer in lastResort && renderer !in ordered) {
                    add(Reasons.lastTry(renderer.name))
                } else {
                    add(Reasons.backup(renderer.name, index))
                }
                if (standing(renderer) == LocalHistory.Standing.CRASHED_EARLY) add(Reasons.crashedBefore(renderer.name))
                gpuEnv.forEach { add(it.reason) }
            }
            val apiReason = when {
                vulkanOverrideIgnored -> Reasons.apiVulkanIgnored(version)
                apiOverride != null && renderer.api == apiOverride -> Reasons.userApi(renderer.api)
                renderer.api == GraphicsApi.VULKAN -> Reasons.apiVulkan()
                vulkanBlocker != null -> Reasons.apiOpenGlVulkanUnsupported(vulkanBlocker)
                era.gameHasVulkanBackend -> Reasons.apiOpenGlForced()
                else -> Reasons.apiOpenGl()
            }
            LaunchConfig(
                renderer = renderer.rendererId,
                graphicsApi = renderer.api,
                heapMb = heap.mb,
                minHeapMb = minOf(rules.xmsMaxMb, heap.mb),
                jvmArgs = jvm.args,
                env = renderer.env,
                driverEnv = gpuEnv.flatMap { it.env.entries }.associate { it.key to it.value },
                reasons = rendererReasons + apiReason + heap.reasons + jvm.reasons + displayReasons,
                display = display,
            )
        }
    }

    private fun DeviceProfile.vulkanVersion(): String = vulkan?.let { "${it.apiMajor}.${it.apiMinor}" } ?: "?"

    private data class Choice(val mb: Int, val reasons: List<Reason>)

    private data class JvmChoice(val args: List<String>, val reasons: List<Reason>)

    private fun heapChoice(device: DeviceProfile, instance: Instance, modCount: Int): Choice {
        val settings = instance.settings
        val reasons = mutableListOf<Reason>()
        val user = settings.heapMbOverride?.takeIf { it > 0 }
        val mb = if (user != null) {
            val max = heapPolicy.maxHeapMb(device)
            val min = minOf(heapPolicy.minHeapMb(), max)
            val clamped = user.coerceIn(min, max)
            reasons += Reasons.heapUser(clamped)
            when {
                clamped == user -> Unit
                user > max && !device.is64Bit && max == HeapPolicy.CAP_32BIT_MB -> reasons += Reasons.heap32BitCap(HeapPolicy.CAP_32BIT_MB)
                else -> reasons += Reasons.heapClamped(user, clamped, min, max)
            }
            clamped
        } else {
            val default = heapPolicy.defaultHeapMb(device)
            val start = heapPolicy.startHeapMb(device, instance.minecraftVersion, instance.loader, modCount)
            val totalMb = device.totalMemBytes / (1024 * 1024)
            reasons += if (start > default) Reasons.heapPack(start, modCount, totalMb) else Reasons.heapDefault(default, totalMb)
            if (heapPolicy.isCappedBy32Bit(device)) reasons += Reasons.heap32BitCap(HeapPolicy.CAP_32BIT_MB)
            start
        }
        if (heapPolicy.isTooLowForMods(mb)) reasons += Reasons.heapLowForMods(mb)
        return Choice(mb, reasons)
    }

    private fun jvmChoice(rules: AutoSetupRules, heapMb: Int, extra: List<String>): JvmChoice {
        val args = listOf("-Xms${minOf(rules.xmsMaxMb, heapMb)}m", "-Xmx${heapMb}m") + rules.jvmFlags + extra
        val reasons = listOf(Reasons.jvmShortPauses()) + if (extra.isNotEmpty()) listOf(Reasons.jvmUserArgs()) else emptyList()
        return JvmChoice(args, reasons)
    }
}
